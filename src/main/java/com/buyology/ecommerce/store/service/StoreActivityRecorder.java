package com.buyology.ecommerce.store.service;

import com.buyology.ecommerce.activity.service.ActivityActions;
import com.buyology.ecommerce.activity.service.ActivityChanges;
import com.buyology.ecommerce.activity.service.ActivityNames;
import com.buyology.ecommerce.activity.service.ActivityService;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.store.domain.Store;
import com.buyology.ecommerce.store.domain.StoreProduct;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * Puts store changes in the activity history: the store's own details, its admins and locations,
 * the products it sells and what it sells them for.
 *
 * <p>A listing's price is recorded on the PRODUCT, with the store, so it shows in the product's
 * history; adding a product to a store or taking it off is recorded on the STORE.
 */
@Component
public class StoreActivityRecorder {

    private static final DateTimeFormatter WHEN =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    private final ActivityService activity;
    private final ActivityNames names;

    public StoreActivityRecorder(ActivityService activity, ActivityNames names) {
        this.activity = activity;
        this.names = names;
    }

    /** A store listing's price and settings, as the history compares them. */
    public record Listing(String price, String salePrice, String saleStarts, String saleEnds,
                          String listed, String onlineShop, String business) {
    }

    public Listing listing(StoreProduct sp) {
        return new Listing(
                ActivityChanges.amount(sp.getStorePrice(), null),
                sale(sp.getDiscountType(), sp.getDiscountValue()),
                when(sp.getDiscountStartsAt()),
                when(sp.getDiscountEndsAt()),
                yesNo(sp.getIsActive()),
                yesNo(sp.getB2cEnabled()),
                yesNo(sp.getB2bEnabled()));
    }

    /**
     * A listing changed: "changed the price" when its price, sale or sale dates moved, else "edited
     * the product" (listed or not, shop or business channel). Nothing is recorded when nothing moved.
     */
    public void listingChanged(StoreProduct sp, Listing before, String note) {
        if (sp == null || before == null) return;
        Listing after = listing(sp);
        ActivityChanges price = ActivityChanges.of()
                .change("price", before.price(), after.price())
                .change("salePrice", before.salePrice(), after.salePrice())
                .change("saleStarts", before.saleStarts(), after.saleStarts())
                .change("saleEnds", before.saleEnds(), after.saleEnds());
        ActivityChanges other = ActivityChanges.of()
                .change("listed", before.listed(), after.listed())
                .change("onlineShop", before.onlineShop(), after.onlineShop())
                .change("business", before.business(), after.business());
        if (price.isEmpty() && other.isEmpty()) return;
        String action = price.isEmpty() ? ActivityActions.PRODUCT_UPDATE : ActivityActions.PRODUCT_PRICE_CHANGE;
        UUID productId = sp.getProduct() == null ? null : sp.getProduct().getId();
        UUID storeId = sp.getStore() == null ? null : sp.getStore().getId();
        activity.record(action, ActivityActions.PRODUCT, productId, names.productTitle(productId), storeId,
                price.addAll(other), note);
    }

    /**
     * A store's variant of a product changed: "changed the price" when its price moved, "changed the
     * stock" when only its stock did, else "edited the product". Recorded on the product, with the store.
     */
    public void variantChanged(StoreProduct sp, String variantSku, ActivityChanges price, ActivityChanges stock,
                               ActivityChanges other) {
        if (sp == null || (price.isEmpty() && stock.isEmpty() && other.isEmpty())) return;
        String action = !price.isEmpty() ? ActivityActions.PRODUCT_PRICE_CHANGE
                : other.isEmpty() ? ActivityActions.PRODUCT_STOCK_CHANGE
                : ActivityActions.PRODUCT_UPDATE;
        UUID productId = sp.getProduct() == null ? null : sp.getProduct().getId();
        UUID storeId = sp.getStore() == null ? null : sp.getStore().getId();
        ActivityChanges all = ActivityChanges.of().set("variant", variantSku).addAll(price).addAll(stock).addAll(other);
        activity.record(action, ActivityActions.PRODUCT, productId, names.productTitle(productId), storeId, all);
    }

    /** A change to the store itself, or to what belongs to it (admins, locations, products). */
    public void store(String action, Store store, ActivityChanges changes) {
        if (store == null) return;
        activity.record(action, ActivityActions.STORE, store.getId(), store.getName(), store.getId(), changes);
    }

    public String productTitle(UUID productId) {
        return names.productTitle(productId);
    }

    public String personName(UUID userId) {
        return names.personName(userId);
    }

    /** "999" for a fixed sale price, "10% off" for a percentage. */
    static String sale(Product.DiscountType type, BigDecimal value) {
        if (type == null || value == null) return null;
        String v = ActivityChanges.amount(value, null);
        return type == Product.DiscountType.PERCENTAGE ? v + "% off" : v;
    }

    static String when(Instant at) {
        return at == null ? null : WHEN.format(at);
    }

    static String yesNo(Boolean b) {
        return b == null ? null : (b ? "Yes" : "No");
    }
}
