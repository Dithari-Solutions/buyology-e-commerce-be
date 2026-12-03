package com.buyology.ecommerce.infrastructure.catalogue;

import com.buyology.ecommerce.product.domain.Brand;
import com.buyology.ecommerce.product.domain.BrandTranslation;
import com.buyology.ecommerce.product.domain.GlobalSpecGroup;
import com.buyology.ecommerce.product.domain.GlobalSpecGroupTranslation;
import com.buyology.ecommerce.product.domain.GlobalSpecOption;
import com.buyology.ecommerce.product.domain.GlobalSpecOptionTranslation;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.domain.ProductAccessory;
import com.buyology.ecommerce.product.domain.ProductCategory;
import com.buyology.ecommerce.product.domain.ProductCategoryTranslation;
import com.buyology.ecommerce.product.domain.ProductMedia;
import com.buyology.ecommerce.product.domain.ProductSpecGroup;
import com.buyology.ecommerce.product.domain.ProductSpecGroupTranslation;
import com.buyology.ecommerce.product.domain.ProductSpecOption;
import com.buyology.ecommerce.product.domain.ProductSpecOptionTranslation;
import com.buyology.ecommerce.product.domain.ProductTranslation;
import com.buyology.ecommerce.product.domain.ProductVariant;
import com.buyology.ecommerce.product.domain.ProductVariantOption;
import com.buyology.ecommerce.product.domain.SpecCode;
import com.buyology.ecommerce.review.domain.ProductReviewStats;
import com.buyology.ecommerce.store.domain.Country;
import com.buyology.ecommerce.store.domain.Store;
import com.buyology.ecommerce.store.domain.StoreLocation;
import com.buyology.ecommerce.store.domain.StoreOperatingHours;
import com.buyology.ecommerce.store.domain.StoreProduct;
import com.buyology.ecommerce.store.domain.StoreProductVariant;
import com.buyology.ecommerce.store.domain.StoreTranslation;
import jakarta.persistence.Table;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Hears every write to a catalogue table that goes through Hibernate, and asks for a version bump
 * after the transaction commits.
 *
 * <p>A Hibernate {@link StatementInspector} sees every SQL statement the application prepares: the
 * inserts, updates and deletes of ordinary entity saves, and the bulk JPQL and native updates that
 * entity listeners never see (stock takes on order placement, stock returns on cancellation, warranty
 * propagation, spec detaching). One hook therefore covers every write path, the admin, supplier,
 * store-admin, import, ERP, distributor and scheduled ones alike, including ones written after this
 * class. The only writes it cannot hear are those that bypass Hibernate (JdbcTemplate: none touch
 * these tables) and those made outside the application, such as a manual psql session; the cache's
 * soft TTL bounds those, and {@code POST /api/admin/catalogue/refresh} announces them.
 *
 * <p>SELECTs are rejected on their first character, so the read path pays almost nothing. The
 * inspector returns every statement unchanged and never throws.
 */
public final class CatalogueChangeDetector implements StatementInspector {

    private static final Logger log = LoggerFactory.getLogger(CatalogueChangeDetector.class);

    /**
     * Every entity whose rows any catalogue response reads: /api/product (cards, detail, filters,
     * search, related), /api/category and /api/brand.
     *
     * <p>Store, country, location, hours and translation rows decide which market a product is sold
     * in and at what price; review stats are the rating on every card. Missing an entity here means a
     * change to it waits for the soft TTL, so anything a catalogue response might read belongs here.
     */
    static final List<Class<?>> CATALOGUE_ENTITIES = List.of(
            Product.class, ProductTranslation.class, ProductMedia.class, ProductAccessory.class,
            ProductVariant.class, ProductVariantOption.class,
            ProductSpecGroup.class, ProductSpecGroupTranslation.class,
            ProductSpecOption.class, ProductSpecOptionTranslation.class,
            GlobalSpecGroup.class, GlobalSpecGroupTranslation.class,
            GlobalSpecOption.class, GlobalSpecOptionTranslation.class, SpecCode.class,
            ProductCategory.class, ProductCategoryTranslation.class,
            Brand.class, BrandTranslation.class,
            Store.class, StoreTranslation.class, StoreLocation.class, StoreOperatingHours.class,
            StoreProduct.class, StoreProductVariant.class, Country.class,
            ProductReviewStats.class);

    /** The tables of {@link #CATALOGUE_ENTITIES}, read from their mappings so a rename follows. */
    static final Set<String> CATALOGUE_TABLES = CATALOGUE_ENTITIES.stream()
            .map(CatalogueChangeDetector::tableOf)
            .collect(Collectors.toUnmodifiableSet());

    /**
     * A DML verb and the table it writes, anywhere in the statement (a CTE can hide one after WITH).
     * The verb must be preceded by a separator and followed by whitespace, so column names such as
     * {@code updated_at} never match, and {@code FOR UPDATE OF x} or {@code DO UPDATE SET} yield a
     * "table" that is never a catalogue one.
     */
    private static final Pattern DML = Pattern.compile(
            "(?:^|[\\s(;,])(?:insert\\s+into|update|delete\\s+from|merge\\s+into|truncate(?:\\s+table)?)\\s+"
                    + "(?:only\\s+)?(?:\"?\\w+\"?\\.)?\"?(\\w+)\"?",
            Pattern.CASE_INSENSITIVE);

    /**
     * The columns an order or a cancellation moves: stock counts and the in/out-of-stock flag. An
     * UPDATE that sets nothing else is a stock-only change, and its bump may wait a little longer
     * ({@link CatalogueCacheSettings#stockBumpDelay()}) so a run of orders is one invalidation.
     * Checkout re-checks stock itself, so a card showing a count a few seconds old misleads nobody.
     */
    static final Set<String> STOCK_COLUMNS = Set.of(
            "stock_quantity", "available_quantity", "availability_status", "stock", "stock_on_hand");

    /** The SET clause of an UPDATE, up to WHERE, RETURNING or FROM, or the end. */
    private static final Pattern SET_CLAUSE = Pattern.compile(
            "\\sset\\s+(.*?)(?:\\swhere\\s|\\sreturning\\s|\\sfrom\\s|$)",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);

    /** Hears a write. In production {@link CatalogueVersionService#bumpAfterCommit(String, boolean)}. */
    @FunctionalInterface
    public interface Listener {
        void changed(String reason, boolean stockOnly);
    }

    /** What one statement writes: the catalogue table, and whether only stock columns. */
    record Write(String table, boolean stockOnly) {}

    private final Set<String> tables;
    private final Listener listener;

    public CatalogueChangeDetector(Listener listener) {
        this(CATALOGUE_TABLES, listener);
    }

    CatalogueChangeDetector(Set<String> tables, Listener listener) {
        this.tables = tables;
        this.listener = listener;
    }

    @Override
    public String inspect(String sql) {
        try {
            Write write = catalogueWrite(sql);
            if (write != null) {
                listener.changed((write.stockOnly() ? "stock in " : "write to ") + write.table(), write.stockOnly());
            }
        } catch (RuntimeException e) {
            // Never break a statement over cache bookkeeping.
            log.debug("Catalogue change detection failed: {}", e.toString());
        }
        return sql;
    }

    /** The first catalogue table this statement writes, or null when it writes none. */
    String catalogueTableWrittenBy(String sql) {
        Write write = catalogueWrite(sql);
        return write == null ? null : write.table();
    }

    /** What this statement writes to the catalogue, or null when it writes none of it. */
    Write catalogueWrite(String sql) {
        if (sql == null) return null;
        int start = 0;
        int length = sql.length();
        while (start < length && Character.isWhitespace(sql.charAt(start))) start++;
        if (start >= length) return null;
        switch (Character.toLowerCase(sql.charAt(start))) {
            case 'i', 'u', 'd', 'm', 't', 'w', '/', '(' -> { }
            default -> {
                return null; // SELECT, CALL, VALUES, SET, SHOW...
            }
        }
        Matcher matcher = DML.matcher(sql);
        String first = null;
        int found = 0;
        while (matcher.find()) {
            String table = matcher.group(1).toLowerCase(Locale.ROOT);
            if (!tables.contains(table)) continue;
            found++;
            if (first == null) first = table;
        }
        if (first == null) return null;
        // Stock-only needs the whole statement to be one plain UPDATE: a CTE or a second write
        // could hide anything, and then it is an ordinary change.
        boolean stockOnly = found == 1 && Character.toLowerCase(sql.charAt(start)) == 'u'
                && setsOnlyStock(sql.substring(start));
        return new Write(first, stockOnly);
    }

    /** True when the UPDATE's SET clause assigns stock columns and nothing else. */
    static boolean setsOnlyStock(String update) {
        Matcher set = SET_CLAUSE.matcher(update);
        if (!set.find()) return false;
        List<String> assignments = splitTopLevel(set.group(1));
        if (assignments.isEmpty()) return false;
        for (String assignment : assignments) {
            int equals = assignment.indexOf('=');
            if (equals <= 0) return false;
            String column = assignment.substring(0, equals).trim().replace("\"", "");
            int dot = column.lastIndexOf('.');
            if (dot >= 0) column = column.substring(dot + 1);
            if (!STOCK_COLUMNS.contains(column.toLowerCase(Locale.ROOT))) return false;
        }
        return true;
    }

    /** Splits on commas outside parentheses and quotes. */
    private static List<String> splitTopLevel(String clause) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        boolean quoted = false;
        int from = 0;
        for (int i = 0; i < clause.length(); i++) {
            char c = clause.charAt(i);
            if (c == '\'') quoted = !quoted;
            else if (!quoted && c == '(') depth++;
            else if (!quoted && c == ')') depth--;
            else if (!quoted && depth == 0 && c == ',') {
                parts.add(clause.substring(from, i));
                from = i + 1;
            }
        }
        parts.add(clause.substring(from));
        return parts;
    }

    private static String tableOf(Class<?> entity) {
        Table table = entity.getAnnotation(Table.class);
        if (table == null || table.name().isBlank()) {
            throw new IllegalStateException(entity.getSimpleName() + " must name its @Table for catalogue change detection");
        }
        return table.name().toLowerCase(Locale.ROOT);
    }
}
