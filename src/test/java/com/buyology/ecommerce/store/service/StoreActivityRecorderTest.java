package com.buyology.ecommerce.store.service;

import com.buyology.ecommerce.activity.service.ActivityActions;
import com.buyology.ecommerce.activity.service.ActivityChanges;
import com.buyology.ecommerce.activity.service.ActivityNames;
import com.buyology.ecommerce.activity.service.ActivityService;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.store.domain.Store;
import com.buyology.ecommerce.store.domain.StoreProduct;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StoreActivityRecorderTest {

    private final ActivityService activity = mock(ActivityService.class);
    private final ActivityNames names = mock(ActivityNames.class);
    private final StoreActivityRecorder recorder = new StoreActivityRecorder(activity, names);

    private final UUID productId = UUID.randomUUID();
    private final UUID storeId = UUID.randomUUID();
    private final StoreProduct sp = mock(StoreProduct.class);

    StoreActivityRecorderTest() {
        Product product = mock(Product.class);
        when(product.getId()).thenReturn(productId);
        Store store = mock(Store.class);
        when(store.getId()).thenReturn(storeId);
        when(sp.getProduct()).thenReturn(product);
        when(sp.getStore()).thenReturn(store);
        when(sp.getStorePrice()).thenReturn(new BigDecimal("1000.00"));
        when(sp.getIsActive()).thenReturn(true);
        when(sp.getB2cEnabled()).thenReturn(true);
        when(sp.getB2bEnabled()).thenReturn(false);
        when(names.productTitle(productId)).thenReturn("Laptop");
    }

    private ActivityChanges recorded(String action, String note) {
        ArgumentCaptor<ActivityChanges> c = ArgumentCaptor.forClass(ActivityChanges.class);
        verify(activity).record(eq(action), eq(ActivityActions.PRODUCT), eq(productId), eq("Laptop"), eq(storeId),
                c.capture(), note == null ? isNull() : eq(note));
        return c.getValue();
    }

    @Test
    void aSaleIsAPriceChangeOnTheProductWithTheStore() {
        StoreActivityRecorder.Listing before = recorder.listing(sp);
        when(sp.getDiscountType()).thenReturn(Product.DiscountType.PERCENTAGE);
        when(sp.getDiscountValue()).thenReturn(new BigDecimal("20"));
        when(sp.getDiscountEndsAt()).thenReturn(Instant.parse("2026-12-31T20:00:00Z"));

        recorder.listingChanged(sp, before, "Put on the flash sale");

        assertThat(recorded(ActivityActions.PRODUCT_PRICE_CHANGE, "Put on the flash sale").list()).containsExactly(
                new ActivityChanges.Change("salePrice", null, "20% off"),
                new ActivityChanges.Change("saleEnds", null, "2026-12-31 20:00 UTC"));
    }

    @Test
    void takingAListingOffTheShopIsAnEdit() {
        StoreActivityRecorder.Listing before = recorder.listing(sp);
        when(sp.getIsActive()).thenReturn(false);
        recorder.listingChanged(sp, before, null);
        assertThat(recorded(ActivityActions.PRODUCT_UPDATE, null).list())
                .containsExactly(new ActivityChanges.Change("listed", "Yes", "No"));
    }

    @Test
    void anUnchangedListingRecordsNothing() {
        recorder.listingChanged(sp, recorder.listing(sp), null);
        recorder.listingChanged(sp, null, null);
        verifyNoInteractions(activity);
    }

    @Test
    void aVariantsStockAloneIsAStockChange() {
        recorder.variantChanged(sp, "LAP-16GB", ActivityChanges.of(),
                ActivityChanges.of().change("stock", 4, 2), ActivityChanges.of());
        ArgumentCaptor<ActivityChanges> c = ArgumentCaptor.forClass(ActivityChanges.class);
        verify(activity).record(eq(ActivityActions.PRODUCT_STOCK_CHANGE), eq(ActivityActions.PRODUCT), eq(productId),
                eq("Laptop"), eq(storeId), c.capture());
        assertThat(c.getValue().list()).containsExactly(
                new ActivityChanges.Change("variant", null, "LAP-16GB"),
                new ActivityChanges.Change("stock", "4", "2"));
    }

    @Test
    void salePricesReadAsPeopleSayThem() {
        assertThat(StoreActivityRecorder.sale(Product.DiscountType.FIXED, new BigDecimal("899.00"))).isEqualTo("899");
        assertThat(StoreActivityRecorder.sale(Product.DiscountType.PERCENTAGE, new BigDecimal("12.5"))).isEqualTo("12.50% off");
        assertThat(StoreActivityRecorder.sale(null, BigDecimal.TEN)).isNull();
        assertThat(StoreActivityRecorder.yesNo(null)).isNull();
    }
}
