package com.buyology.ecommerce.infrastructure.catalogue;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Which statements count as a catalogue change. The statements are shaped like what Hibernate 6
 * generates for this schema (entity DML, bulk JPQL with an alias, native SQL); CatalogueChangeDetectionIT
 * checks the real generated SQL against a real database.
 */
class CatalogueChangeDetectorTest {

    private final List<String> reasons = new ArrayList<>();
    private final List<Boolean> stockOnly = new ArrayList<>();
    private final CatalogueChangeDetector detector = new CatalogueChangeDetector((reason, stock) -> {
        reasons.add(reason);
        stockOnly.add(stock);
    });

    @Test
    void everyCatalogueEntityNamesItsTable() {
        assertEquals(CatalogueChangeDetector.CATALOGUE_ENTITIES.size(), CatalogueChangeDetector.CATALOGUE_TABLES.size(),
                "two entities on one table, or one without a name");
        for (String table : List.of("products", "product_translations", "product_media", "product_variants",
                "product_spec_groups", "product_spec_options", "global_spec_groups", "global_spec_options",
                "spec_codes", "product_categories", "product_category_translations", "brands",
                "brand_translations", "stores", "store_translations", "store_locations", "store_operating_hours",
                "store_products", "store_product_variants", "countries", "product_review_stats",
                "product_accessories", "product_variant_options")) {
            assertTrue(CatalogueChangeDetector.CATALOGUE_TABLES.contains(table), table);
        }
    }

    @Test
    void entityWritesAreHeard() {
        for (String sql : List.of(
                "insert into products (brand_id,created_at,id) values (?,?,?)",
                "update products set name=?,updated_at=? where id=?",
                "delete from product_media where id=?",
                "insert into product_translations (language,name,product_id,id) values (?,?,?,?)",
                "update store_products set price=?,discount_price=?,discount_ends_at=? where id=?",
                "delete from brand_translations where id=?")) {
            assertNotNull(detector.catalogueTableWrittenBy(sql), sql);
        }
    }

    @Test
    void bulkAndNativeWritesAreHeard() {
        assertEquals("products", detector.catalogueTableWrittenBy(
                "update products p1_0 set warranty_months=?,updated_at=? where p1_0.warranty_preset_id=?"));
        assertEquals("store_products", detector.catalogueTableWrittenBy(
                "UPDATE store_products SET stock_on_hand = stock_on_hand - ? WHERE store_id = ? AND product_id = ?"));
        assertEquals("product_spec_options", detector.catalogueTableWrittenBy(
                "update product_spec_options pso1_0 set global_spec_option_id=null where pso1_0.global_spec_option_id=?"));
        assertEquals("products", detector.catalogueTableWrittenBy("update \"products\" set status=? where id=?"));
        assertEquals("products", detector.catalogueTableWrittenBy("update public.products set status=? where id=?"));
        assertEquals("products", detector.catalogueTableWrittenBy("  /* purge */ delete from products where status='DELETED'"));
        assertEquals("products", detector.catalogueTableWrittenBy("truncate table products"));
        assertEquals("store_products", detector.catalogueTableWrittenBy(
                "with moved as (update store_products set stock_on_hand=0 where id=? returning id) select count(*) from moved"));
        assertEquals("products", detector.catalogueTableWrittenBy(
                "merge into products as t using (values (?)) as s(id) on t.id=s.id when matched then update set status=?"));
    }

    @Test
    void readsAndOtherTablesAreIgnored() {
        for (String sql : List.of(
                "select p1_0.id,p1_0.name from products p1_0 where p1_0.id=?",
                "select p1_0.id from products p1_0 where p1_0.id=? for update of p1_0",
                "select * from store_products sp where sp.updated_at > ?",
                "insert into orders (id,total) values (?,?)",
                "update orders set status=? where id=?",
                "delete from cart_items where cart_id=?",
                "insert into order_items (product_id,id) values (?,?) on conflict (id) do update set product_id=excluded.product_id",
                "update carts set updated_at=? where id=?",
                "insert into audit_events (detail) values ('update products set x=1')",
                "",
                "   ")) {
            assertNull(detector.catalogueTableWrittenBy(sql), sql);
        }
        assertNull(detector.catalogueTableWrittenBy(null));
    }

    @Test
    void stockCountsAloneAreAStockOnlyChange() {
        assertStockOnly(true, "update products p1_0 set stock_quantity=(p1_0.stock_quantity-?) where p1_0.id=? and p1_0.stock_quantity>=?");
        assertStockOnly(true, "update products set available_quantity=(available_quantity+?) where id=?");
        assertStockOnly(true, "update products p1_0 set availability_status=? where p1_0.id=? and p1_0.availability_status=?");
        assertStockOnly(true, "UPDATE store_products SET stock_on_hand = COALESCE(stock_on_hand, 0) + ? WHERE id = ?");
        assertStockOnly(true, "update store_product_variants spv1_0 set stock=(spv1_0.stock-?) where spv1_0.variant_id=?");
        assertStockOnly(true, "update products p1_0 set stock_quantity=case when p1_0.stock_quantity<? then 0 else (p1_0.stock_quantity-?) end where p1_0.id=?");
    }

    @Test
    void anythingBeyondStockIsAnOrdinaryChange() {
        assertStockOnly(false, "update store_products set price=?,stock_on_hand=? where id=?");
        assertStockOnly(false, "update products set stock_quantity=?,updated_at=? where id=?");
        assertStockOnly(false, "update products p1_0 set warranty_months=?,updated_at=? where p1_0.warranty_preset_id=?");
        assertStockOnly(false, "insert into store_products (stock_on_hand,id) values (?,?)");
        assertStockOnly(false, "delete from store_products where id=?");
        assertStockOnly(false, "with x as (update store_products set stock_on_hand=0 returning id) update products set stock_quantity=0");
    }

    private void assertStockOnly(boolean expected, String sql) {
        CatalogueChangeDetector.Write write = detector.catalogueWrite(sql);
        assertNotNull(write, sql);
        assertEquals(expected, write.stockOnly(), sql);
    }

    @Test
    void theInspectorHandsEveryStatementBackUnchangedAndReportsTheWrite() {
        String write = "update products set name=? where id=?";
        String read = "select * from products";
        assertSame(write, detector.inspect(write));
        assertSame(read, detector.inspect(read));
        assertEquals(List.of("write to products"), reasons);
        assertEquals(List.of(false), stockOnly);

        detector.inspect("UPDATE store_products SET stock_on_hand = stock_on_hand + ? WHERE id = ?");
        assertEquals("stock in store_products", reasons.get(1));
        assertEquals(true, stockOnly.get(1));
    }

    @Test
    void aFailingListenerNeverBreaksTheStatement() {
        CatalogueChangeDetector failing = new CatalogueChangeDetector((reason, stock) -> {
            throw new IllegalStateException("redis down");
        });
        String sql = "update products set name=? where id=?";
        assertSame(sql, failing.inspect(sql));
    }
}
