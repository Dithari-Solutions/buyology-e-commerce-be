package com.buyology.ecommerce.order.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.cart.domain.Cart;
import com.buyology.ecommerce.cart.domain.CartItem;
import com.buyology.ecommerce.cart.repository.CartItemRepository;
import com.buyology.ecommerce.cart.repository.CartRepository;
import com.buyology.ecommerce.cart.service.CartCheckoutCleanupService;
import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.enums.OrderPaymentMethod;
import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import com.buyology.ecommerce.order.dto.BuyNowOrderRequest;
import com.buyology.ecommerce.order.dto.CreateOrderRequest;
import com.buyology.ecommerce.order.dto.OrderResponse;
import com.buyology.ecommerce.order.event.PaymentSucceededEvent;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.payment.domain.PaymentTransaction;
import com.buyology.ecommerce.payment.enums.PaymentStatus;
import com.buyology.ecommerce.payment.repository.PaymentTransactionRepository;
import com.buyology.ecommerce.payment.service.PaidAmountPolicy;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.store.domain.Country;
import com.buyology.ecommerce.store.domain.Store;
import com.buyology.ecommerce.store.domain.StoreProduct;
import com.buyology.ecommerce.store.repository.StoreProductRepository;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.user.domain.UserProfiles;
import com.buyology.ecommerce.user.repository.UserProfilesRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Constructor;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Pins the order locks are taken in. Credential, then cart, then order: see {@code CartRowLock}.
 *
 * <p>Checkout holds the cart while it supersedes the order standing on it. Settling a payment holds
 * the order and ends by clearing the cart. Left alone those two run in opposite directions, and a
 * customer paying at the gateway while re-submitting the checkout has the database kill one of them.
 * If that is the listener, the payment stays captured with the order still unpaid until the
 * reconciler comes round, so the fix is not a retry but one fixed order everywhere.
 */
class CartLockOrderTest {

    private final UUID userId = UUID.randomUUID();
    private final UUID credentialId = UUID.randomUUID();
    private final Object[] dependencies;
    private final OrderService service;
    private final EntityManager entityManager = mock(EntityManager.class);
    private final Cart cart = new Cart();
    private final Order order = new Order();
    private final PaymentTransaction payment = new PaymentTransaction();

    CartLockOrderTest() throws Exception {
        Constructor<?> ctor = OrderService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        dependencies = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            dependencies[i] = types[i] == ObjectMapper.class ? new ObjectMapper()
                    : types[i].isPrimitive()
                    ? java.lang.reflect.Array.get(java.lang.reflect.Array.newInstance(types[i], 1), 0)
                    : mock(types[i]);
        }
        service = spy((OrderService) ctor.newInstance(dependencies));
        ReflectionTestUtils.setField(service, "entityManager", entityManager);

        AuthCredentials credential = new AuthCredentials();
        credential.setId(credentialId);
        credential.setUserId(userId);
        cart.setId(UUID.randomUUID());
        cart.setAuthCredential(credential);
        cart.setStatus(Cart.CartStatus.CHECKED_OUT);

        order.setId(UUID.randomUUID());
        order.setCartId(cart.getId());
        order.setStatus(OrderStatus.PENDING_PAYMENT);
        ReflectionTestUtils.setField(order, "createdAt", Instant.now().minusSeconds(3600));

        payment.setId(UUID.randomUUID());
        payment.setAppOrderId(order.getId());
        payment.setStatus(PaymentStatus.SUCCESS);

        when(dependency(CartRepository.class).findById(cart.getId())).thenReturn(Optional.of(cart));
        when(dependency(OrderRepository.class).findById(order.getId())).thenReturn(Optional.of(order));
        when(dependency(PaymentTransactionRepository.class).findById(payment.getId()))
                .thenReturn(Optional.of(payment));
        when(dependency(PaidAmountPolicy.class).covers(order, payment)).thenReturn(true);
    }

    private <T> T dependency(Class<T> type) {
        for (Object value : dependencies) if (type.isInstance(value)) return type.cast(value);
        throw new IllegalArgumentException(type.getName());
    }

    private CartRepository carts() {
        return dependency(CartRepository.class);
    }

    @Test
    void settlingAPaymentTakesTheCartBeforeTheOrder() {
        service.onPaymentSucceeded(new PaymentSucceededEvent(order.getId(), payment.getId()));

        InOrder locks = inOrder(carts(), entityManager);
        locks.verify(carts()).lockForEdit(cart);
        locks.verify(entityManager).refresh(order, LockModeType.PESSIMISTIC_WRITE);
    }

    @Test
    void theReconcilerTakesTheCartBeforeTheOrderToo() {
        when(dependency(OrderRepository.class).findPendingWithSuccessfulPayment(any(), any(Pageable.class)))
                .thenReturn(List.of(order));

        service.reconcileStuckPayments();

        InOrder locks = inOrder(carts(), entityManager);
        locks.verify(carts()).lockForEdit(cart);
        locks.verify(entityManager).refresh(order, LockModeType.PESSIMISTIC_WRITE);
    }

    @Test
    void anOrderWithNoCartStillSettles() {
        // A B2B quote order keeps the quote's id in cart_id, so there is no basket to lock.
        order.setCartId(UUID.randomUUID());

        service.onPaymentSucceeded(new PaymentSucceededEvent(order.getId(), payment.getId()));

        assertEquals(OrderStatus.PAID, order.getStatus());
        verify(carts(), never()).lockForEdit(any());
    }

    @Test
    void theCartFirstListenerHoldsTheCartBeforeItReadsAnything() {
        payment.setAppOrderId(null);
        payment.setCartId(cart.getId());
        cart.setStatus(Cart.CartStatus.ABANDONED);

        service.onPaymentSucceeded(new PaymentSucceededEvent(null, payment.getId()));

        verify(carts()).lockForEdit(cart);
        verify(dependency(CartItemRepository.class), never()).findByCartIdAndSelectedTrue(any());
    }

    @Test
    void checkoutTakesTheCartBeforeReadingItsStatusOrLines() {
        // A cart that closed while this request queued must be judged by what the lock returned.
        doAnswer(call -> {
            cart.setStatus(Cart.CartStatus.ABANDONED);
            return null;
        }).when(carts()).lockForEdit(cart);
        CreateOrderRequest request = new CreateOrderRequest();
        request.setCartId(cart.getId());

        assertThrows(IllegalStateException.class, () -> service.createOrder(userId, credentialId, request));

        verify(dependency(CartItemRepository.class), never()).findByCartIdAndSelectedTrue(any());
    }

    @Test
    void nobodyCanHoldAStrangersCart() {
        // The lock would otherwise be a way to stall another shopper's basket by guessing a cart id.
        CreateOrderRequest request = new CreateOrderRequest();
        request.setCartId(cart.getId());

        assertThrows(IllegalArgumentException.class,
                () -> service.createOrder(UUID.randomUUID(), UUID.randomUUID(), request));

        verify(carts(), never()).lockForEdit(any());
    }

    @Test
    void aCashBuyNowClosesTheCartThroughAFreshCopyNotTheDetachedOne() {
        // A cash order clears its cart inside createOrder. That bulk delete detaches the session and
        // the cart is saved through a merged copy, so the instance createBuyNowOrder built is left
        // behind at the old version, and with @Version on Cart writing it again would fail the order.
        // On card orders the two are the same instance; here they are not, which is the case to pin.
        Product product = new Product();
        product.setId(UUID.randomUUID());
        Country country = new Country();
        country.setCode("UAE");
        country.setCurrency("AED");
        Store store = new Store();
        store.setId(UUID.randomUUID());
        store.setCountry(country);
        StoreProduct listing = new StoreProduct(store, product, new BigDecimal("100.00"));
        when(dependency(StoreProductRepository.class)
                .findByStore_IdAndProduct_IdAndIsActiveTrue(store.getId(), product.getId()))
                .thenReturn(Optional.of(listing));
        when(dependency(UserProfilesRepository.class).findByUserId(userId))
                .thenReturn(Optional.of(new UserProfiles()));
        when(dependency(AuthCredentialRepository.class).findById(credentialId))
                .thenReturn(Optional.of(cart.getAuthCredential()));

        Cart built = new Cart();
        built.setId(UUID.randomUUID());
        when(carts().save(any(Cart.class))).thenAnswer(call -> {
            Cart saved = call.getArgument(0);
            if (saved.getId() == null) saved.setId(built.getId());
            return saved;
        });
        Cart merged = new Cart();
        merged.setId(built.getId());
        when(carts().findById(built.getId())).thenReturn(Optional.of(merged));
        doReturn(new OrderResponse()).when(service).createOrder(any(UUID.class), any(UUID.class), any(CreateOrderRequest.class));

        BuyNowOrderRequest request = new BuyNowOrderRequest();
        request.setProductId(product.getId());
        request.setStoreId(store.getId());
        request.setQuantity(1);
        request.setPaymentMethod(OrderPaymentMethod.CASH_ON_DELIVERY);

        service.createBuyNowOrder(userId, credentialId, request);

        assertEquals(Cart.CartStatus.ABANDONED, merged.getStatus());
        ArgumentCaptor<Cart> writes = ArgumentCaptor.forClass(Cart.class);
        verify(carts(), atLeastOnce()).save(writes.capture());
        assertSame(merged, writes.getValue(), "the last write must go through the fresh copy");
    }

    @Test
    void clearingACartTakesItsLockBeforeTouchingAnyRow() {
        CartRepository cartRepo = mock(CartRepository.class);
        CartItemRepository items = mock(CartItemRepository.class);
        var specs = mock(com.buyology.ecommerce.cart.repository.CartItemSpecSelectionRepository.class);
        when(cartRepo.findById(cart.getId())).thenReturn(Optional.of(cart));
        when(items.findByCartId(cart.getId())).thenReturn(List.<CartItem>of());

        new CartCheckoutCleanupService(cartRepo, items, specs).clearOrderedItems(cart.getId());

        InOrder lock = inOrder(cartRepo, specs, items);
        lock.verify(cartRepo).lockForEdit(cart);
        lock.verify(specs).deleteSelectedByCartId(cart.getId());
        lock.verify(items).deleteSelectedByCartId(cart.getId());
    }
}
