package com.buyology.ecommerce.store.service;

import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.product.repository.ProductTranslationRepository;
import com.buyology.ecommerce.product.repository.ProductVariantRepository;
import com.buyology.ecommerce.store.domain.Store;
import com.buyology.ecommerce.store.domain.StoreProduct;
import com.buyology.ecommerce.store.dto.AssignProductRequest;
import com.buyology.ecommerce.store.dto.UpdateStoreProductRequest;
import com.buyology.ecommerce.store.repository.StoreProductRepository;
import com.buyology.ecommerce.store.repository.StoreProductVariantRepository;
import com.buyology.ecommerce.store.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Pins that a consumer listing has a price, and what "on sale to consumers" means.
 *
 * <p>A B2B quote listing can sensibly hold a placeholder, because nobody is ever charged it. In the
 * consumer shop the same zero is a free product: the dashboard refuses it, but the API did not, and
 * the listing's price is what the cart charges.
 */
class ConsumerListingPriceTest {

    private static final UUID STORE = UUID.randomUUID();
    private static final UUID PRODUCT = UUID.randomUUID();
    private static final UUID LISTING = UUID.randomUUID();

    private final StoreRepository stores = mock(StoreRepository.class);
    private final ProductRepository products = mock(ProductRepository.class);
    private final StoreProductRepository listings = mock(StoreProductRepository.class);
    private final StoreProductVariantRepository variants = mock(StoreProductVariantRepository.class);
    private final StoreProductService service = new StoreProductService(
            stores, products, mock(ProductVariantRepository.class),
            mock(ProductTranslationRepository.class), listings, variants);

    private final Store store = new Store();
    private final Product product = new Product();

    @BeforeEach
    void setUp() {
        store.setId(STORE);
        product.setId(PRODUCT);
        product.setStatus("ACTIVE");
        when(stores.findById(STORE)).thenReturn(Optional.of(store));
        when(products.findById(PRODUCT)).thenReturn(Optional.of(product));
        when(listings.findByStore_IdAndProduct_Id(STORE, PRODUCT)).thenReturn(Optional.empty());
        when(listings.save(any(StoreProduct.class))).thenAnswer(call -> {
            StoreProduct saved = call.getArgument(0);
            if (saved.getId() == null) saved.setId(LISTING);
            return saved;
        });
        when(variants.findByStoreProduct_Id(any())).thenReturn(List.of());
    }

    private static AssignProductRequest assign(String price, Boolean consumer) {
        AssignProductRequest request = new AssignProductRequest();
        request.setProductId(PRODUCT);
        request.setStorePrice(new BigDecimal(price));
        request.setB2cEnabled(consumer);
        return request;
    }

    private StoreProduct existing(String price, boolean consumer) {
        StoreProduct listing = new StoreProduct(store, product, new BigDecimal(price));
        listing.setId(LISTING);
        listing.setB2cEnabled(consumer);
        when(listings.findById(LISTING)).thenReturn(Optional.of(listing));
        return listing;
    }

    // ── Writing a listing ────────────────────────────────────────────────────

    @Test
    void aConsumerListingCannotBeAssignedAtZero() {
        assertThrows(IllegalArgumentException.class, () -> service.assignProduct(STORE, assign("0.00", true)));

        verify(listings, never()).save(any());
    }

    @Test
    void omittingTheChannelMeansConsumerSoZeroIsRefusedThere() {
        // The request's b2cEnabled defaults to true, so a placeholder sent with no flags is on sale.
        AssignProductRequest request = assign("0.00", null);

        assertThrows(IllegalArgumentException.class, () -> service.assignProduct(STORE, request));
    }

    @Test
    void aQuoteOnlyListingMayStillHoldAPlaceholder() {
        // Hidden from the consumer shop, so nobody is charged it. Refusing this would break B2B setup.
        assertEquals(201, service.assignProduct(STORE, assign("0.00", false)).getStatusCode().value());
    }

    @Test
    void anOrdinaryListingIsUntouched() {
        assertEquals(201, service.assignProduct(STORE, assign("1500.00", true)).getStatusCode().value());
    }

    @Test
    void reassigningARemovedListingAtZeroIsRefusedToo() {
        StoreProduct removed = existing("100.00", true);
        removed.setDeletedAt(Instant.now());
        when(listings.findByStore_IdAndProduct_Id(STORE, PRODUCT)).thenReturn(Optional.of(removed));

        assertThrows(IllegalArgumentException.class, () -> service.assignProduct(STORE, assign("0.00", true)));
    }

    @Test
    void aLivePriceCannotBeEditedDownToZero() {
        existing("100.00", true);
        UpdateStoreProductRequest update = new UpdateStoreProductRequest();
        update.setStorePrice(BigDecimal.ZERO);

        assertThrows(IllegalArgumentException.class, () -> service.updateStoreProduct(STORE, LISTING, update));
    }

    @Test
    void aQuoteOnlyPlaceholderCannotBeSwitchedOnForConsumers() {
        existing("0.00", false);
        UpdateStoreProductRequest update = new UpdateStoreProductRequest();
        update.setB2cEnabled(true);

        assertThrows(IllegalArgumentException.class, () -> service.updateStoreProduct(STORE, LISTING, update));
    }

    @Test
    void aPlaceholderIsStillEditableWhileItStaysQuoteOnly() {
        existing("0.00", false);
        UpdateStoreProductRequest update = new UpdateStoreProductRequest();
        update.setIsActive(true);

        assertEquals(200, service.updateStoreProduct(STORE, LISTING, update).getStatusCode().value());
    }

    @Test
    void anEditThatDoesNotTouchPriceOrChannelStillWorksOnAnOldZeroListing() {
        // A listing already stored badly must stay manageable: switching it off is how it gets fixed.
        existing("0.00", true);
        UpdateStoreProductRequest update = new UpdateStoreProductRequest();
        update.setIsActive(false);

        assertEquals(200, service.updateStoreProduct(STORE, LISTING, update).getStatusCode().value());
    }

    // ── What "on sale to consumers" means ─────────────────────────────────────

    private static StoreProduct listing() {
        return new StoreProduct(new Store(), new Product(), new BigDecimal("100.00"));
    }

    @Test
    void anActiveConsumerListingWithAPriceIsOnSale() {
        assertTrue(listing().isOnConsumerSale());
    }

    @Test
    void aB2bOnlyListingIsNot() {
        StoreProduct listing = listing();
        listing.setB2cEnabled(false);
        assertFalse(listing.isOnConsumerSale());
    }

    @Test
    void aRemovedListingIsNot() {
        StoreProduct listing = listing();
        listing.setDeletedAt(Instant.now());
        assertFalse(listing.isOnConsumerSale());
    }

    @Test
    void aSwitchedOffListingIsNot() {
        StoreProduct listing = listing();
        listing.setIsActive(false);
        assertFalse(listing.isOnConsumerSale());
    }

    @Test
    void aZeroPricedListingIsNot() {
        StoreProduct listing = listing();
        listing.setStorePrice(BigDecimal.ZERO);
        assertFalse(listing.isOnConsumerSale());
    }

    @Test
    void aListingWithNoPriceIsNot() {
        StoreProduct listing = listing();
        listing.setStorePrice(null);
        assertFalse(listing.isOnConsumerSale());
    }
}
