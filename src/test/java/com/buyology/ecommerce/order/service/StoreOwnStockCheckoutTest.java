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
import com.buyology.ecommerce.order.domain.OrderItem;
import com.buyology.ecommerce.order.domain.enums.DeliveryMethod;
import com.buyology.ecommerce.order.dto.CreateOrderRequest;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.product.domain.InsufficientStockException;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.domain.ProductVariant;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.product.repository.ProductSpecOptionRepository;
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
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.lang.reflect.Constructor;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

/**
 * Per-store stock (V84) at checkout and add-to-cart: a distributor's region-store listing sells only the units
 * in that store and never touches the product-wide counts; a Dithari listing behaves exactly as before.
 */
class StoreOwnStockCheckoutTest {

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

    StoreOwnStockCheckoutTest() throws Exception {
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
        country.setCode("IND");
        country.setCurrency("INR");
        store.setId(UUID.randomUUID());
        store.setCountry(country);
        product.setId(UUID.randomUUID());
        product.setSku("LAPTOP-1");
        product.setStatus("ACTIVE");
        listing.setStore(store);
        listing.setProduct(product);
        listing.setStorePrice(PRICE);
        activeListings.add(listing);

        cart.setId(UUID.randomUUID());
        cart.setAuthCredential(credential);
        cart.setCountryCode("IND");
        cart.setCurrency("INR");
        cart.setStatus(Cart.CartStatus.CHECKED_OUT);
        cart.setTotalPrice(PRICE.multiply(BigDecimal.valueOf(2)));

        line.setId(UUID.randomUUID());
        line.setCart(cart);
        line.setProduct(product);
        line.setStoreId(store.getId());
        line.setQuantity(2);
        line.setSelected(true);
        line.setUnitPrice(PRICE);
        line.setTotalPrice(PRICE.multiply(BigDecimal.valueOf(2)));

        UserProfiles profile = new UserProfiles();
        profile.setUser(user);
        profile.setPhoneNumber("+919812345678");
        UserAddress address = new UserAddress();
        address.setId(UUID.randomUUID());
        address.setUser(user);
        address.setCountry("IND");

        request.setCartId(cart.getId());
        request.setAddressId(address.getId());
        request.setDeliveryMethod(DeliveryMethod.REGULAR);

        when(dependency(CartRepository.class).findById(cart.getId())).thenReturn(Optional.of(cart));
        when(dependency(CartItemRepository.class).findByCartIdAndSelectedTrue(cart.getId())).thenReturn(List.of(line));
        when(dependency(StoreProductRepository.class).findActiveByStoreIdsAndProductIds(any(), any()))
                .thenReturn(activeListings);
        when(dependency(StoreProductRepository.class)
                .findByStore_IdAndProduct_IdAndIsActiveTrue(store.getId(), product.getId()))
                .thenReturn(Optional.of(listing));
        when(dependency(UserProfilesRepository.class).findByUserId(userId)).thenReturn(Optional.of(profile));
        when(dependency(UserAddressRepository.class).findById(address.getId())).thenReturn(Optional.of(address));
        when(dependency(CurrencyExchangeService.class).convert(any(), any(), any())).thenAnswer(inv -> inv.getArgument(0));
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

    private StoreProductRepository listings() {
        return dependency(StoreProductRepository.class);
    }

    /** The listing is a distributor's: it keeps this many units of its own. */
    private void storeOwns(int units) {
        when(listings().findStockOnHand(store.getId(), product.getId())).thenReturn(Optional.of(units));
    }

    private OrderItem lastSavedLine() {
        ArgumentCaptor<Order> saved = ArgumentCaptor.forClass(Order.class);
        verify(dependency(OrderRepository.class), atLeastOnce()).save(saved.capture());
        Order order = saved.getValue();
        assertEquals(1, order.getItems().size());
        return order.getItems().get(0);
    }

    // ── Checkout ─────────────────────────────────────────────────────────────

    @Test
    void aDistributorListingTakesTheUnitsFromTheStoreAndNeverFromTheProductWideCounts() {
        storeOwns(5);
        // Dithari's own counts say plenty, and say "tracked": none of it may be touched for this line.
        product.setAvailableQuantity(100);
        product.setStockQuantity(100);
        product.setAvailabilityStatus(Product.AvailabilityStatus.IN_STOCK);
        when(listings().takeStoreStock(store.getId(), product.getId(), 2)).thenReturn(1);

        service.createOrder(userId, credentialId, request);

        verify(listings()).takeStoreStock(store.getId(), product.getId(), 2);
        ProductRepository products = dependency(ProductRepository.class);
        verify(products, never()).takeAvailableQuantity(any(), anyInt());
        verify(products, never()).decrementStockFlooredAtZero(any(), anyInt());
        verify(products, never()).decrementStockIfAvailable(any(), anyInt());
        verify(products, never()).markOutOfStockIfAvailableDepleted(any());
        verify(products, never()).markOutOfStockIfDepleted(any());
        assertTrue(lastSavedLine().isStoreStockTaken(), "the release has to know where the units came from");
    }

    @Test
    void aDistributorListingWithTooFewUnitsRefusesTheOrder() {
        storeOwns(1);
        when(listings().takeStoreStock(store.getId(), product.getId(), 2)).thenReturn(0);
        // Even though Dithari's product-wide count would cover it.
        product.setAvailableQuantity(100);

        InsufficientStockException refused = assertThrows(InsufficientStockException.class,
                () -> service.createOrder(userId, credentialId, request));

        assertEquals("LAPTOP-1", refused.getProductSku());
        verify(dependency(ProductRepository.class), never()).takeAvailableQuantity(any(), anyInt());
    }

    @Test
    void aDistributorVariantLineTakesFromItsStoreVariantRowOnly() {
        storeOwns(0);
        ProductVariant variant = new ProductVariant();
        variant.setId(UUID.randomUUID());
        variant.setProduct(product);
        line.setVariant(variant);
        product.setAvailableQuantity(100);
        when(dependency(StoreProductVariantRepository.class)
                .decrementStock(store.getId(), product.getId(), variant.getId(), 2)).thenReturn(1);

        service.createOrder(userId, credentialId, request);

        verify(dependency(StoreProductVariantRepository.class), times(1))
                .decrementStock(store.getId(), product.getId(), variant.getId(), 2);
        verify(listings(), never()).takeStoreStock(any(), any(), anyInt());
        verify(dependency(ProductRepository.class), never()).takeAvailableQuantity(any(), anyInt());
        assertTrue(lastSavedLine().isStoreStockTaken());
    }

    @Test
    void aDithariListingSellsFromTheProductWideCountExactlyAsBefore() {
        // No own count (the default for every Dithari listing).
        product.setAvailableQuantity(10);
        product.setAvailabilityStatus(Product.AvailabilityStatus.IN_STOCK);
        when(dependency(ProductRepository.class).takeAvailableQuantity(product.getId(), 2)).thenReturn(1);

        service.createOrder(userId, credentialId, request);

        verify(dependency(ProductRepository.class)).takeAvailableQuantity(product.getId(), 2);
        verify(dependency(ProductRepository.class)).markOutOfStockIfAvailableDepleted(product.getId());
        verify(listings(), never()).takeStoreStock(any(), any(), anyInt());
        assertFalse(lastSavedLine().isStoreStockTaken());
    }

    @Test
    void aDithariListingIsStillRefusedByTheProductWideCount() {
        product.setAvailableQuantity(1);
        when(dependency(ProductRepository.class).takeAvailableQuantity(product.getId(), 2)).thenReturn(0);

        assertThrows(InsufficientStockException.class, () -> service.createOrder(userId, credentialId, request));
        verify(listings(), never()).takeStoreStock(any(), any(), anyInt());
    }

    // ── Add to cart ──────────────────────────────────────────────────────────

    private final CartItemRepository cartItems = mock(CartItemRepository.class);

    private ResponseEntity<?> addToCart(int quantity) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(userId, null, List.of()));
        AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
        when(credentials.findById(credentialId)).thenReturn(Optional.of(credential));
        ProductRepository products = mock(ProductRepository.class);
        when(products.findById(product.getId())).thenReturn(Optional.of(product));
        CartRepository carts = mock(CartRepository.class);
        Cart active = new Cart();
        active.setId(UUID.randomUUID());
        active.setAuthCredential(credential);
        active.setStatus(Cart.CartStatus.ACTIVE);
        when(carts.findFirstByAuthCredentialIdAndStatusOrderByUpdatedAtDesc(credentialId, Cart.CartStatus.ACTIVE))
                .thenReturn(Optional.of(active));
        listing.setB2cEnabled(true);
        listing.setIsActive(true);
        CartService cartService = new CartService(
                carts,
                cartItems,
                mock(CartItemSpecSelectionRepository.class),
                credentials,
                products,
                mock(ProductVariantRepository.class),
                mock(ProductSpecOptionRepository.class),
                listings(),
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
        add.setQuantity(quantity);
        try {
            return cartService.addItem(credentialId, add);
        } catch (RuntimeException afterTheLineWasWritten) {
            // The response builder past the line write needs far more than this test wires; what is checked
            // here is whether the line was written at all, and with what.
            return null;
        }
    }

    @Test
    void dithariOutOfStockDoesNotBlockADistributorListingWithUnits() {
        product.setAvailabilityStatus(Product.AvailabilityStatus.OUT_OF_STOCK);
        listing.setStockOnHand(3);
        storeOwns(3);

        addToCart(2);

        ArgumentCaptor<CartItem> added = ArgumentCaptor.forClass(CartItem.class);
        verify(cartItems).save(added.capture());
        assertEquals(2, added.getValue().getQuantity());
    }

    @Test
    void aDistributorListingCapsTheLineAtTheStoresUnits() {
        product.setAvailableQuantity(100);   // Dithari's count does not lift the store's ceiling
        listing.setStockOnHand(3);
        storeOwns(3);

        ResponseEntity<?> refused = addToCart(4);

        assertNotNull(refused);
        assertEquals(409, refused.getStatusCode().value());
        assertEquals("Only 3 left in stock.", message(refused));
        verify(cartItems, never()).save(any());
    }

    @Test
    void aDistributorListingWithNoUnitsLeftCannotBeAdded() {
        product.setAvailableQuantity(100);
        listing.setStockOnHand(0);
        storeOwns(0);

        ResponseEntity<?> refused = addToCart(1);

        assertNotNull(refused);
        assertEquals(409, refused.getStatusCode().value());
        verify(cartItems, never()).save(any());
    }

    @Test
    void aDithariOutOfStockProductIsRefusedAsBefore() {
        product.setAvailabilityStatus(Product.AvailabilityStatus.OUT_OF_STOCK);

        ResponseEntity<?> refused = addToCart(1);

        assertNotNull(refused);
        assertEquals(409, refused.getStatusCode().value());
        assertEquals("This product is out of stock.", message(refused));
    }

    @Test
    void aDithariListingIsStillCappedByTheProductWideCount() {
        product.setAvailableQuantity(2);

        ResponseEntity<?> refused = addToCart(3);

        assertNotNull(refused);
        assertEquals(409, refused.getStatusCode().value());
        assertEquals("Only 2 left in stock.", message(refused));
        verify(listings(), never()).takeStoreStock(any(), any(), anyInt());
    }

    @Test
    void theUnstubbedRepositoryMeansNoOwnStock() {
        // Guards the default every other test relies on: a listing with no row answer keeps no own count.
        assertTrue(listings().findStockOnHand(store.getId(), product.getId()).isEmpty());
    }

    private static String message(ResponseEntity<?> response) {
        return ((com.buyology.ecommerce.common.response.ApiResponse<?>) response.getBody()).getMessage();
    }
}
