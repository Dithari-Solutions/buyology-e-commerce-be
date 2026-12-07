package com.buyology.ecommerce.product.service;

import com.buyology.ecommerce.activity.service.ActivityActions;
import com.buyology.ecommerce.activity.service.ActivityChanges;
import com.buyology.ecommerce.activity.service.ActivityNames;
import com.buyology.ecommerce.activity.service.ActivityService;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.domain.ProductTranslation;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Puts product changes in the activity history. ProductService takes a {@link Snapshot} before an
 * edit and one after, and this records the fields that differ, under the most specific action: only
 * the stock changed → "changed the stock", only the status → "changed the status", else "edited".
 */
@Component
public class ProductActivityRecorder {

    /** Fields whose values are written down; descriptions are long, so only that they changed. */
    private static final Set<String> FIELD_ONLY = Set.of("description.en", "description.az", "description.ar");
    private static final Set<String> STOCK = Set.of("stock", "availableQuantity", "availability");

    private final ActivityService activity;
    private final ActivityNames names;

    public ProductActivityRecorder(ActivityService activity, ActivityNames names) {
        this.activity = activity;
        this.names = names;
    }

    /** A product's fields as the history compares them, in a fixed order. */
    public record Snapshot(String title, Map<String, String> fields) {
    }

    public Snapshot snapshot(Product p, List<ProductTranslation> translations) {
        Map<String, String> f = new LinkedHashMap<>();
        if (translations != null) {
            for (String lang : List.of("EN", "AZ", "AR")) {
                ProductTranslation t = translations.stream()
                        .filter(x -> x.getLanguage() != null && lang.equalsIgnoreCase(x.getLanguage()))
                        .findFirst().orElse(null);
                f.put("title." + lang.toLowerCase(), t == null ? null : t.getTitle());
                f.put("description." + lang.toLowerCase(), t == null ? null : t.getDescription());
            }
        }
        f.put("status", p.getStatus());
        f.put("sku", p.getSku());
        f.put("category", p.getCategory() == null ? null : names.categoryName(p.getCategory().getId()));
        f.put("brand", p.getBrand() == null ? null : names.brandName(p.getBrand().getId()));
        f.put("type", str(p.getProductType()));
        f.put("availability", str(p.getAvailabilityStatus()));
        f.put("stock", str(p.getStockQuantity()));
        f.put("availableQuantity", str(p.getAvailableQuantity()));
        f.put("warrantyMonths", str(p.getWarrantyMonths()));
        f.put("refurbished", str(p.getIsRefurbished()));
        f.put("condition", str(p.getRefurbGrade()));
        f.put("superDeal", str(p.getIsSuperDeal()));
        f.put("limitedStock", str(p.getIsLimitedStock()));
        return new Snapshot(titleOf(translations), f);
    }

    /** An edit: the fields that differ between the two snapshots, plus any {@code extra} (photos, specs). */
    public void recordEdit(UUID productId, Snapshot before, Snapshot after, ActivityChanges extra) {
        ActivityChanges c = ActivityChanges.of();
        boolean onlyStock = true;
        boolean onlyStatus = true;
        for (Map.Entry<String, String> e : after.fields().entrySet()) {
            String field = e.getKey();
            String was = before.fields().get(field);
            String now = e.getValue();
            if (java.util.Objects.equals(was, now)) continue;
            if (FIELD_ONLY.contains(field)) c.touched(field, was, now);
            else c.change(field, was, now);
            if (!STOCK.contains(field)) onlyStock = false;
            if (!"status".equals(field)) onlyStatus = false;
        }
        if (extra != null && !extra.isEmpty()) {
            c.addAll(extra);
            onlyStock = false;
            onlyStatus = false;
        }
        if (c.isEmpty()) return;
        String action = onlyStock ? ActivityActions.PRODUCT_STOCK_CHANGE
                : onlyStatus ? ActivityActions.PRODUCT_STATUS_CHANGE
                : ActivityActions.PRODUCT_UPDATE;
        String label = after.title() != null ? after.title() : before.title();
        activity.record(action, ActivityActions.PRODUCT, productId, label, null, c);
    }

    /** Created, moved to the trash, restored, status set, deleted for good. */
    public void record(String action, UUID productId, String title, ActivityChanges changes) {
        record(action, productId, title, changes, null);
    }

    public void record(String action, UUID productId, String title, ActivityChanges changes, String note) {
        activity.record(action, ActivityActions.PRODUCT, productId,
                title != null ? title : names.productTitle(productId), null, changes, note);
    }

    /** The product's specifications as one line, only to tell whether an edit changed them. */
    public String specs(UUID productId) {
        return names.productSpecs(productId);
    }

    /** The English title, else the first one there is. */
    static String titleOf(List<ProductTranslation> translations) {
        if (translations == null) return null;
        String any = null;
        for (ProductTranslation t : translations) {
            if (t.getTitle() == null || t.getTitle().isBlank()) continue;
            if ("EN".equalsIgnoreCase(t.getLanguage())) return t.getTitle();
            if (any == null) any = t.getTitle();
        }
        return any;
    }

    private static String str(Object v) {
        if (v == null) return null;
        if (v instanceof Boolean b) return b ? "Yes" : "No";
        return v instanceof Enum<?> e ? e.name() : String.valueOf(v);
    }
}
