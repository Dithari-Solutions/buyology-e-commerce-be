package com.buyology.ecommerce.order.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.cart.domain.Cart;
import com.buyology.ecommerce.cart.domain.CartItem;
import com.buyology.ecommerce.cart.dto.AddToCartRequest;
import com.buyology.ecommerce.cart.repository.CartItemRepository;
import com.buyology.ecommerce.cart.repository.CartItemSpecSelectionRepository;
import com.buyology.ecommerce.cart.repository.CartRepository;
import com.buyology.ecommerce.cart.service.CartService;
import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.enums.DeliveryMethod;
import com.buyology.ecommerce.order.dto.BuyNowOrderRequest;
import com.buyology.ecommerce.order.dto.CreateOrderRequest;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.product.repository.ProductSpecOptionRepository;
import com.buyology.ecommerce.product.repository.ProductTranslationRepository;
import com.buyology.ecommerce.product.repository.ProductVariantRepository;
import com.buyology.ecommerce.store.domain.Country;
import com.buyology.ecommerce.store.domain.Store;
import com.buyology.ecommerce.store.domain.StoreProduct;
import com.buyology.ecommerce.store.repository.StoreLocationRepository;
import com.buyology.ecommerce.store.repository.StoreOperatingHoursRepository;
import com.buyology.ecommerce.store.repository.StoreProductRepository;
import com.buyology.ecommerce.store.repository.StoreProductVariantRepository;
import com.buyology.ecommerce.user.domain.UserAddress;
import com.buyology.ecommerce.user.domain.UserProfiles;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserAddressRepository;
import com.buyology.ecommerce.user.repository.UserProfilesRepository;
import com.buyology.ecommerce.user.service.AccountStatusValidator;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.lang.reflect.Constructor;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Pins that only what is on sale to consumers can be bought, at all three doors.
 *
 * <p>Browsing hides {@code b2cEnabled=false}, but add-to-cart and Buy Now only asked {@code isActive},
 * and product ids are public: anyone signed in could buy a quote-only product at its stored price, with
 * no membership, no quote and no minimum, and a placeholder price became a direct loss.
 *
 * <p>The third door is checkout. A line already in a basket used to be "refused by the stock guards"
 * when its listing went away, but those guards only look at variant lines: every other line went
 * straight through, at the price it was stamped with.
 */
class CheckoutListingGuardTest {

    private static final BigDecimal PRICE = new BigDecimal("500.00");

    private final UUID userId = UUID.randomUUID();
    private final UUID credentialId = UUID.randomUUID();
    private final Object[] dependencies;
    private final OrderService service;
    private final Cart cart = new Cart();
    private final CartItem line = new CartItem();
    private final Product product = new Product();
    private final Store store = new Store();
    private final StoreProduct listing = new StoreProduct();
    private final List<StoreProduct> activeListings = new ArrayList<>();
    private final CreateOrderRequest request = new CreateOrderRequest();
    private final AuthCredentials credential = new AuthCredentials();

    CheckoutListingGuardTest() throws Exception {
        Constructor<?> ctor = OrderService.class.getDeclaredConstructors()[0];
        dependencies = new Object[ctor.getParameterCount()];
        for (int i = 0; i < dependencies.length; i++) {
            Class<?> type = ctor.getParameterTypes()[i];
            dependencies[i] = type == ObjectMapper.class ? new ObjectMapper()
                    : type.isPrimitive()
                    ? java.lang.reflect.Array.get(java.lang.reflect.Array.newInstance(type, 1), 0)
                    : mock(type);
        }
        service = (OrderService) ctor.newInstance(dependencies);

        Users user = new Users();
        user.setId(userId);
        credential.setId(credentialId);
        credential.setUserId(userId);

        Country country = new Country();
        country.setCode("UAE");
        country.setCurrency("AED");
        store.setId(UUID.randomUUID());
        store.setCountry(country);
        product.setId(UUID.randomUUID());
        product.setSku("QUOTE-ONLY-1");
        product.setStatus("ACTIVE");
        listing.setStore(store);
        listing.setProduct(product);
        listing.setStorePrice(PRICE);
        activeListings.add(listing);

        cart.setId(UUID.randomUUID());
        cart.setAuthCredential(credential);
        cart.setCountryCode("UAE");
        cart.setCurrency("AED");
        cart.setStatus(Cart.CartStatus.CHECKED_OUT);
        cart.setTotalPrice(PRICE);

        line.setId(UUID.randomUUID());
        line.setCart(cart);
        line.setProduct(product);
        line.setStoreId(store.getId());
        line.setQuantity(1);
        line.setSelected(true);
        line.setUnitPrice(PRICE);
        line.setTotalPrice(PRICE);

        UserProfiles profile = new UserProfiles();
        profile.setUser(user);
        profile.setPhoneNumber("+971501234567");
        UserAddress address = new UserAddress();
        address.setId(UUID.randomUUID());
        address.setUser(user);
        address.setCountry("UAE");

        request.setCartId(cart.getId());
        request.setAddressId(address.getId());
        request.setDeliveryMethod(DeliveryMethod.REGULAR);

        when(dependency(CartRepository.class).findById(cart.getId())).thenReturn(Optional.of(cart));
        when(dependency(CartItemRepository.class).findByCartIdAndSelectedTrue(cart.getId()))
                .thenReturn(List.of(line));
        when(dependency(StoreProductRepository.class).findActiveByStoreIdsAndProductIds(any(), any()))
                .thenReturn(activeListings);
        when(dependency(StoreProductRepository.class)
                .findByStore_IdAndProduct_IdAndIsActiveTrue(store.getId(), product.getId()))
                .thenReturn(Optional.of(listing));
        when(dependency(UserProfilesRepository.class).findByUserId(userId)).thenReturn(Optional.of(profile));
        when(dependency(UserAddressRepository.class).findById(address.getId())).thenReturn(Optional.of(address));
        when(dependency(CurrencyExchangeService.class).convert(any(), any(), any()))
                .thenAnswer(inv -> inv.getArgument(0));
        when(dependency(DeliveryFeePolicy.class).feeAed(any(), any(), any())).thenReturn(BigDecimal.ZERO);
        when(dependency(VatPolicy.class).vatIncludedIn(any(), any())).thenReturn(BigDecimal.ZERO);
        when(dependency(OrderRepository.class).save(any(Order.class))).thenAnswer(inv -> {
            Order order = inv.getArgument(0);
            if (order.getId() == null) order.setId(UUID.randomUUID());
            return order;
        });
    }

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    private <T> T dependency(Class<T> type) {
        for (Object value : dependencies) if (type.isInstance(value)) return type.cast(value);
        throw new IllegalArgumentException(type.getName());
    }

    private void assertCheckoutRefused() {
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> service.createOrder(userId, credentialId, request));

        assertTrue(refused.getMessage().contains("QUOTE-ONLY-1"), "the shopper has to be told which item");
        assertTrue(refused.getMessage().toLowerCase().contains("basket"), refused.getMessage());
        verify(dependency(OrderRepository.class), never()).save(any());
    }

    // ── Checkout ─────────────────────────────────────────────────────────────

    @Test
    void anOrdinaryLineChecksOutAsBefore() {
        assertEquals(0, PRICE.compareTo(service.createOrder(userId, credentialId, request).getTotalAmount()));
    }

    @Test
    void aLineThatBecameQuoteOnlyIsRefused() {
        listing.setB2cEnabled(false);

        assertCheckoutRefused();
    }

    @Test
    void aLineWhoseListingWasRemovedIsRefused() {
        // Removal sets isActive=false, so the listing is simply missing from the live ones.
        activeListings.clear();

        assertCheckoutRefused();
    }

    @Test
    void aLineWhoseListingCarriesATombstoneIsRefused() {
        listing.setDeletedAt(Instant.now());

        assertCheckoutRefused();
    }

    @Test
    void aLineOnAZeroPricedListingIsRefused() {
        listing.setStorePrice(BigDecimal.ZERO);

        assertCheckoutRefused();
    }

    @Test
    void aLineWhoseProductWasDeletedIsRefused() {
        product.setDeletedAt(Instant.now());

        assertCheckoutRefused();
    }

    @Test
    void theTranslatedTitleIsUsedWhenThereIsOne() {
        listing.setB2cEnabled(false);
        when(dependency(ProductTranslationRepository.class).findTitleRowsByProductIds(any()))
                .thenReturn(List.<Object[]>of(new Object[]{product.getId(), "EN", "Bulk Laptop Pack"}));

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> service.createOrder(userId, credentialId, request));

        assertTrue(refused.getMessage().contains("Bulk Laptop Pack"), refused.getMessage());
    }

    @Test
    void aLineFromBeforeStoresWereStampedIsLeftAlone() {
        // Nothing says which listing it came from, so there is nothing to judge it by, and an honest
        // old basket must not start failing over it.
        line.setStoreId(null);

        assertDoesNotThrow(() -> service.createOrder(userId, credentialId, request));
    }

    @Test
    void afterCaptureNothingIsRefused() {
        // The money is taken. A refusal here strands it with no order: see CapturePhase.
        listing.setB2cEnabled(false);

        assertDoesNotThrow(() -> service.createOrder(
                userId, credentialId, request, OrderService.CapturePhase.AFTER_CAPTURE));
    }

    // ── Buy Now ──────────────────────────────────────────────────────────────

    private BuyNowOrderRequest buyNow() {
        BuyNowOrderRequest buyNow = new BuyNowOrderRequest();
        buyNow.setProductId(product.getId());
        buyNow.setStoreId(store.getId());
        buyNow.setQuantity(1);
        return buyNow;
    }

    @Test
    void buyNowRefusesAQuoteOnlyListing() {
        listing.setB2cEnabled(false);

        var refused = assertThrows(IllegalArgumentException.class,
                () -> service.createBuyNowOrder(userId, credentialId, buyNow()));

        assertEquals("Product is not available in the selected store", refused.getMessage());
    }

    @Test
    void buyNowRefusesARemovedListingAndAZeroPrice() {
        listing.setDeletedAt(Instant.now());
        assertThrows(IllegalArgumentException.class,
                () -> service.createBuyNowOrder(userId, credentialId, buyNow()));

        listing.setDeletedAt(null);
        listing.setStorePrice(BigDecimal.ZERO);
        assertThrows(IllegalArgumentException.class,
                () -> service.createBuyNowOrder(userId, credentialId, buyNow()));
    }

    @Test
    void buyNowRefusesADeletedProduct() {
        product.setDeletedAt(Instant.now());

        var refused = assertThrows(IllegalArgumentException.class,
                () -> service.createBuyNowOrder(userId, credentialId, buyNow()));

        assertEquals("Product not found", refused.getMessage());
    }

    // ── Add to cart ──────────────────────────────────────────────────────────

    private ResponseEntity<?> addToCart() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(userId, null, List.of()));
        AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
        when(credentials.findById(credentialId)).thenReturn(Optional.of(credential));
        ProductRepository products = mock(ProductRepository.class);
        when(products.findById(product.getId())).thenReturn(Optional.of(product));
        CartService cartService = new CartService(
                mock(CartRepository.class),
                mock(CartItemRepository.class),
                mock(CartItemSpecSelectionRepository.class),
                credentials,
                products,
                mock(ProductVariantRepository.class),
                mock(ProductSpecOptionRepository.class),
                dependency(StoreProductRepository.class),
                false,
                false,
                mock(StoreProductVariantRepository.class),
                mock(StoreLocationRepository.class),
                mock(StoreOperatingHoursRepository.class),
                mock(UserProfilesRepository.class),
                mock(AccountStatusValidator.class),
                mock(CurrencyExchangeService.class),
                mock(DeliveryFeePolicy.class),
                new VatPolicy(new BigDecimal("5"), ""));
        AddToCartRequest add = new AddToCartRequest();
        add.setProductId(product.getId());
        add.setStoreId(store.getId());
        add.setQuantity(1);
        return cartService.addItem(credentialId, add);
    }

    @Test
    void addToCartRefusesAQuoteOnlyListing() {
        listing.setB2cEnabled(false);

        assertEquals(404, addToCart().getStatusCode().value());
    }

    @Test
    void addToCartRefusesARemovedListing() {
        listing.setDeletedAt(Instant.now());

        assertEquals(404, addToCart().getStatusCode().value());
    }

    @Test
    void addToCartRefusesAZeroPrice() {
        listing.setStorePrice(BigDecimal.ZERO);

        assertEquals(404, addToCart().getStatusCode().value());
    }

    @Test
    void addToCartRefusesADeletedProduct() {
        product.setDeletedAt(Instant.now());

        assertEquals(404, addToCart().getStatusCode().value());
    }
}
