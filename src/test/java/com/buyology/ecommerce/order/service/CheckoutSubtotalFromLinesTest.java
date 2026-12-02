package com.buyology.ecommerce.order.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.cart.domain.Cart;
import com.buyology.ecommerce.cart.domain.CartItem;
import com.buyology.ecommerce.cart.domain.CartPriceChangedException;
import com.buyology.ecommerce.cart.repository.CartItemRepository;
import com.buyology.ecommerce.cart.repository.CartRepository;
import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.OrderItem;
import com.buyology.ecommerce.order.domain.enums.DeliveryMethod;
import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import com.buyology.ecommerce.order.dto.CreateOrderRequest;
import com.buyology.ecommerce.order.dto.OrderResponse;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.promo.dto.ValidatePromoCodeResponse;
import com.buyology.ecommerce.promo.service.PromoCodeService;
import com.buyology.ecommerce.store.domain.Store;
import com.buyology.ecommerce.store.domain.StoreProduct;
import com.buyology.ecommerce.store.repository.StoreProductRepository;
import com.buyology.ecommerce.user.domain.UserAddress;
import com.buyology.ecommerce.user.domain.UserProfiles;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserAddressRepository;
import com.buyology.ecommerce.user.repository.UserProfilesRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Constructor;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Pins where an order's subtotal comes from: the lines it is built from, never the cart's stored copy.
 *
 * <p>{@code carts.total_price} is a cached sum. Two parallel edits to different lines used to each
 * miss the other's change, and whichever committed last left the stored figure wrong. createOrder
 * then took that figure as the subtotal and copied the real lines beside it with no comparison, so a
 * 20,000 AED laptop and a 10 AED cable could become an order for 10. Paymob only ever sees one
 * synthetic item for that amount, so nothing downstream could notice.
 *
 * <p>Two directions, deliberately different, for the same reason as {@link CheckoutRepricing}: a
 * stored total BELOW the lines is a figure the customer may have been shown and is refused, because
 * carrying on charges more than the screen said; a stored total ABOVE them is simply corrected. A
 * customer who is paying less than they were shown is never stopped to be told so.
 *
 * <p>Runs the real {@code createOrder} with its collaborators mocked by type.
 */
class CheckoutSubtotalFromLinesTest {

    private static final BigDecimal LAPTOP = new BigDecimal("20000.00");
    private static final BigDecimal CABLE = new BigDecimal("10.00");
    private static final BigDecimal BOTH = LAPTOP.add(CABLE);

    private final UUID userId = UUID.randomUUID();
    private final UUID credentialId = UUID.randomUUID();
    private final Object[] dependencies;
    private final OrderService service;
    private final Cart cart = new Cart();
    private final List<CartItem> lines = new ArrayList<>();
    private final List<StoreProduct> listings = new ArrayList<>();
    private final Store store = new Store();
    private final CreateOrderRequest request = new CreateOrderRequest();

    CheckoutSubtotalFromLinesTest() throws Exception {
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
        AuthCredentials credential = new AuthCredentials();
        credential.setId(credentialId);
        credential.setUserId(userId);

        cart.setId(UUID.randomUUID());
        cart.setAuthCredential(credential);
        cart.setCountryCode("UAE");
        cart.setCurrency("AED");
        cart.setStatus(Cart.CartStatus.CHECKED_OUT);
        store.setId(UUID.randomUUID());

        UserProfiles profile = new UserProfiles();
        profile.setUser(user);
        profile.setPhoneNumber("+971501234567");

        UserAddress address = new UserAddress();
        address.setId(UUID.randomUUID());
        address.setUser(user);
        address.setCountry("UAE");
        address.setCity("Dubai");

        request.setCartId(cart.getId());
        request.setAddressId(address.getId());
        request.setDeliveryMethod(DeliveryMethod.REGULAR);

        when(dependency(CartRepository.class).findById(cart.getId())).thenReturn(Optional.of(cart));
        when(dependency(CartItemRepository.class).findByCartIdAndSelectedTrue(cart.getId())).thenReturn(lines);
        when(dependency(StoreProductRepository.class).findActiveByStoreIdsAndProductIds(any(), any()))
                .thenReturn(listings);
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

    private <T> T dependency(Class<T> type) {
        for (Object value : dependencies) if (type.isInstance(value)) return type.cast(value);
        throw new IllegalArgumentException(type.getName());
    }

    /** A selected line and the live listing it prices from, both at {@code unitPrice}. */
    private void line(String sku, BigDecimal unitPrice) {
        Product product = new Product();
        product.setId(UUID.randomUUID());
        product.setSku(sku);

        StoreProduct listing = new StoreProduct();
        listing.setProduct(product);
        listing.setStore(store);
        listing.setStorePrice(unitPrice);
        listings.add(listing);

        CartItem line = new CartItem();
        line.setId(UUID.randomUUID());
        line.setCart(cart);
        line.setProduct(product);
        line.setStoreId(store.getId());
        line.setQuantity(1);
        line.setSelected(true);
        line.setUnitPrice(unitPrice);
        line.setTotalPrice(unitPrice);
        lines.add(line);
    }

    private void laptopAndCableStoredAs(BigDecimal storedTotal) {
        line("LAPTOP", LAPTOP);
        line("CABLE", CABLE);
        cart.setTotalPrice(storedTotal);
    }

    private OrderRepository orders() {
        return dependency(OrderRepository.class);
    }

    // ── The attack ───────────────────────────────────────────────────────────

    @Test
    void aRacedTotalBelowTheLinesCannotBecomeAnOrder() {
        // The whole exploit: the stored total says 10, the rows say a laptop and a cable.
        laptopAndCableStoredAs(CABLE);

        CartPriceChangedException refusal = assertThrows(CartPriceChangedException.class,
                () -> service.createOrder(userId, credentialId, request));

        assertEquals(0, CABLE.compareTo(refusal.getStampedTotal()));
        assertEquals(0, BOTH.compareTo(refusal.getLiveTotal()));
        verify(orders(), never()).save(any());
    }

    @Test
    void aMatchingTotalBuildsTheOrderFromTheLinesAsBefore() {
        laptopAndCableStoredAs(BOTH);

        OrderResponse order = service.createOrder(userId, credentialId, request);

        assertEquals(0, BOTH.compareTo(order.getSubtotal()));
        assertEquals(0, BOTH.compareTo(order.getTotalAmount()));
    }

    // ── The other direction of the same race ─────────────────────────────────

    @Test
    void aStoredTotalAboveTheLinesIsCorrectedAndChargedAtTheLines() {
        // Stopping a customer to say they are paying LESS is a 409 no released client handles.
        laptopAndCableStoredAs(new BigDecimal("40020.00"));

        OrderResponse order = service.createOrder(userId, credentialId, request);

        assertEquals(0, BOTH.compareTo(order.getSubtotal()));
        assertEquals(0, BOTH.compareTo(order.getTotalAmount()));
        assertEquals(0, BOTH.compareTo(cart.getTotalPrice()),
                "the stored copy is written back, so the next read and the reuse check agree with it");
    }

    // ── Everything priced from the subtotal has to read the lines too ─────────

    @Test
    void theFreeDeliveryThresholdIsJudgedOnTheLines() {
        // A total stuck above the threshold must not buy free delivery for a 10 AED basket.
        line("CABLE", CABLE);
        cart.setTotalPrice(new BigDecimal("5000.00"));

        service.createOrder(userId, credentialId, request);

        ArgumentCaptor<BigDecimal> judged = ArgumentCaptor.forClass(BigDecimal.class);
        verify(dependency(DeliveryFeePolicy.class)).feeAed(any(), any(), judged.capture());
        assertEquals(0, CABLE.compareTo(judged.getValue()));
    }

    @Test
    void thePromoMathsIsDoneOnTheLines() {
        line("CABLE", CABLE);
        cart.setTotalPrice(new BigDecimal("5000.00"));
        request.setCouponCode("SAVE");
        PromoCodeService promos = dependency(PromoCodeService.class);
        when(promos.validateForOrder(any(), any(), any(), any(), any()))
                .thenReturn(ValidatePromoCodeResponse.invalid("nope"));

        service.createOrder(userId, credentialId, request);

        ArgumentCaptor<BigDecimal> judged = ArgumentCaptor.forClass(BigDecimal.class);
        verify(promos).validateForOrder(eq("SAVE"), eq(userId), judged.capture(), eq("AED"), any());
        assertEquals(0, CABLE.compareTo(judged.getValue()));
    }

    @Test
    void aPriorOrderCutFromARacedTotalIsNotReused() {
        // An order placed at a raced total before this fix must not be handed back: its subtotal
        // does not match the lines, so it is superseded and the checkout rebuilt at the real figure.
        laptopAndCableStoredAs(BOTH);
        Order raced = new Order();
        raced.setId(UUID.randomUUID());
        raced.setStatus(OrderStatus.PENDING_PAYMENT);
        raced.setSubtotal(CABLE);
        raced.setShippingFee(BigDecimal.ZERO);
        when(orders().findAllByCartIdAndStatusInOrderByCreatedAtDesc(eq(cart.getId()), anyList()))
                .thenReturn(List.of(raced));

        OrderResponse order = service.createOrder(userId, credentialId, request);

        assertEquals(OrderStatus.CANCELLED, raced.getStatus());
        assertEquals(0, BOTH.compareTo(order.getSubtotal()));
    }

    // ── After capture nothing may refuse, but the lines still decide ──────────

    @Test
    void afterCaptureAnOrderCutFromARacedTotalIsRebuiltRatherThanHandedBack() {
        // The one place the stored total can still be wrong when the reuse check runs: before capture
        // it has been reconciled by then. A prior order priced from the raced total matches that total
        // exactly, so comparing against it would hand back an order for 10 with a laptop on it.
        laptopAndCableStoredAs(CABLE);
        Order raced = new Order();
        raced.setId(UUID.randomUUID());
        raced.setStatus(OrderStatus.PENDING_PAYMENT);
        raced.setSubtotal(CABLE);
        raced.setShippingFee(BigDecimal.ZERO);
        raced.setCurrency("AED");
        raced.setCountryCode("UAE");
        raced.setCountry("UAE");
        raced.setDeliveryMethod(DeliveryMethod.REGULAR);
        raced.setDeliveryAddressId(request.getAddressId());
        for (CartItem line : lines) {
            OrderItem item = new OrderItem();
            item.setProductId(line.getProduct().getId());
            item.setStoreId(line.getStoreId());
            item.setQuantity(line.getQuantity());
            item.setUnitPrice(line.getUnitPrice());
            raced.getItems().add(item);
        }
        when(orders().findAllByCartIdAndStatusInOrderByCreatedAtDesc(eq(cart.getId()), anyList()))
                .thenReturn(List.of(raced));

        OrderResponse order = service.createOrder(
                userId, credentialId, request, OrderService.CapturePhase.AFTER_CAPTURE);

        assertEquals(OrderStatus.CANCELLED, raced.getStatus());
        assertEquals(0, BOTH.compareTo(order.getSubtotal()));
    }

    @Test
    void afterCaptureATotalBelowTheLinesIsNotRefusedAndTheOrderShowsTheRealFigure() {
        // A refusal here rolls back the listener and strands a captured payment with no order. The
        // real subtotal makes isPaidAmountSufficient flag the shortfall for a human instead.
        laptopAndCableStoredAs(CABLE);

        OrderResponse order = assertDoesNotThrow(() -> service.createOrder(
                userId, credentialId, request, OrderService.CapturePhase.AFTER_CAPTURE));

        assertEquals(0, BOTH.compareTo(order.getSubtotal()));
        assertEquals(0, CABLE.compareTo(cart.getTotalPrice()),
                "after capture the cart is left exactly as it was, see OrderService.CapturePhase");
    }
}
