package com.buyology.ecommerce.order.service;

import com.buyology.ecommerce.b2b.quote.domain.B2bQuote;
import com.buyology.ecommerce.b2b.quote.domain.B2bQuoteStatus;
import com.buyology.ecommerce.b2b.quote.repository.B2bQuoteRepository;
import com.buyology.ecommerce.b2b.quote.service.B2bQuoteService;
import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.OrderItem;
import com.buyology.ecommerce.order.domain.OrderTrackingEvent;
import com.buyology.ecommerce.order.domain.enums.DeliveryMethod;
import com.buyology.ecommerce.order.domain.enums.OrderPaymentMethod;
import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import com.buyology.ecommerce.order.dto.AdminStatusUpdateRequest;
import com.buyology.ecommerce.order.dto.AdminTrackingUpdateRequest;
import com.buyology.ecommerce.order.repository.OrderItemRepository;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.supplier.domain.Supplier;
import com.buyology.ecommerce.supplier.repository.SupplierRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.data.jpa.repository.Query;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Constructor;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Pins who may say an order has been paid for.
 *
 * <p>PAID is not a fulfilment step. It stamps {@code paidAt}, and {@code paidAt} is what
 * {@code isMoneyCollected()} answers from, so saying it is the same as saying the money is in. The
 * state machine allows PENDING_PAYMENT to PAID because the payment listeners need it, and every other
 * caller inherited that: a supplier with a throwaway customer account could place an order, mark it
 * PAID, summon a real courier, deliver it and request a payout, with no money having moved at all.
 *
 * <p>So PAID comes from the money: the payment listeners, the reconciler, and the credit and bank
 * transfer flows. One route stays for people, because a bank transfer sometimes has to be corrected by
 * hand: a superadmin, through the status endpoint, and nobody else by any other path.
 */
class OrderPaidAuthorityTest {

    private final Object[] dependencies;
    private final OrderService service;
    private final Order order = new Order();
    private final UUID supplierUser = UUID.randomUUID();
    private final Supplier supplier = new Supplier();

    OrderPaidAuthorityTest() throws Exception {
        Constructor<?> ctor = OrderService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        dependencies = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            dependencies[i] = types[i] == ObjectMapper.class ? new ObjectMapper()
                    : types[i].isPrimitive()
                    ? java.lang.reflect.Array.get(java.lang.reflect.Array.newInstance(types[i], 1), 0)
                    : mock(types[i]);
        }
        service = (OrderService) ctor.newInstance(dependencies);

        ReflectionTestUtils.setField(supplier, "id", UUID.randomUUID());
        order.setId(UUID.randomUUID());
        order.setDeliveryMethod(DeliveryMethod.REGULAR);
        order.setStatus(OrderStatus.PENDING_PAYMENT);
        order.getItems().add(line(supplier.getId()));

        when(dependency(SupplierRepository.class).findByUserId(supplierUser)).thenReturn(Optional.of(supplier));
        when(dependency(OrderRepository.class).findById(order.getId())).thenReturn(Optional.of(order));
        when(dependency(OrderRepository.class).save(any(Order.class))).thenAnswer(call -> call.getArgument(0));
    }

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    private <T> T dependency(Class<T> type) {
        for (Object value : dependencies) if (type.isInstance(value)) return type.cast(value);
        throw new IllegalArgumentException(type.getName());
    }

    private OrderItem line(UUID supplierId) {
        OrderItem item = new OrderItem();
        item.setOrder(order);
        item.setProductId(UUID.randomUUID());
        item.setSupplierId(supplierId);
        return item;
    }

    private void paidOrder() {
        order.setStatus(OrderStatus.PAID);
        order.setPaidAt(Instant.now());
    }

    private void signedInAs(String... roles) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                UUID.randomUUID(), null,
                Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList()));
    }

    private static AdminStatusUpdateRequest statusTo(OrderStatus status) {
        AdminStatusUpdateRequest request = new AdminStatusUpdateRequest();
        request.setStatus(status);
        return request;
    }

    private static AdminTrackingUpdateRequest trackingTo(OrderStatus status) {
        AdminTrackingUpdateRequest request = new AdminTrackingUpdateRequest();
        request.setStatus(status);
        return request;
    }

    private void assertNothingMoved(OrderStatus from) {
        assertEquals(from, order.getStatus());
        assertNull(order.getPaidAt());
        assertTrue(order.getTrackingHistory().isEmpty());
        verify(dependency(OrderRepository.class), never()).save(any());
    }

    // ── The exploit ──────────────────────────────────────────────────────────

    @Test
    void aSupplierCannotMarkAnUnpaidOrderPaid() {
        assertThrows(IllegalArgumentException.class,
                () -> service.supplierUpdateStatus(order.getId(), supplierUser, OrderStatus.PAID, null));

        assertNothingMoved(OrderStatus.PENDING_PAYMENT);
        assertFalse(order.isMoneyCollected(), "the forged PAID is what made the money look collected");
    }

    @Test
    void aSupplierCannotPackAnUnpaidCardOrderEither() {
        assertThrows(IllegalStateException.class,
                () -> service.supplierUpdateStatus(order.getId(), supplierUser, OrderStatus.PACKAGING, null));

        assertNothingMoved(OrderStatus.PENDING_PAYMENT);
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class,
            names = {"PENDING_PAYMENT", "PROCESSING", "COURIER_ASSIGNED", "PICKED_UP", "SHIPPED"})
    void aSupplierIsLimitedToFulfilmentStates(OrderStatus target) {
        paidOrder();

        assertThrows(IllegalArgumentException.class,
                () -> service.supplierUpdateStatus(order.getId(), supplierUser, target, null));

        assertEquals(OrderStatus.PAID, order.getStatus());
    }

    @Test
    void aSupplierStillCannotCancelOrFail() {
        paidOrder();

        var refused = assertThrows(IllegalArgumentException.class,
                () -> service.supplierUpdateStatus(order.getId(), supplierUser, OrderStatus.CANCELLED, null));

        assertEquals("Suppliers cannot cancel or fail orders", refused.getMessage());
    }

    @Test
    void aStrangerToTheOrderIsDeniedAsBefore() {
        order.getItems().clear();
        order.getItems().add(line(UUID.randomUUID()));
        paidOrder();

        assertThrows(AccessDeniedException.class,
                () -> service.supplierUpdateStatus(order.getId(), supplierUser, OrderStatus.PACKAGING, null));
    }

    // ── Honest suppliers ─────────────────────────────────────────────────────

    @Test
    void aSupplierPacksAPaidOrderThatIsEntirelyTheirs() {
        paidOrder();

        service.supplierUpdateStatus(order.getId(), supplierUser, OrderStatus.PACKAGING, "packing");

        assertEquals(OrderStatus.PACKAGING, order.getStatus());
    }

    @Test
    void aSupplierPacksACashOrderBeforeItsMoneyArrives() {
        // A cash order's money comes at the end of the journey, so this is the honest case the
        // "paid or cash" rule exists to keep working.
        order.setPaymentMethod(OrderPaymentMethod.CASH_ON_DELIVERY);

        service.supplierUpdateStatus(order.getId(), supplierUser, OrderStatus.PACKAGING, null);

        assertEquals(OrderStatus.PACKAGING, order.getStatus());
        assertNull(order.getPaidAt());
    }

    @Test
    void aSupplierWalksAnOrderThroughToDelivered() {
        paidOrder();
        for (OrderStatus next : List.of(OrderStatus.PACKAGING, OrderStatus.IN_COURIER,
                OrderStatus.IN_TRANSIT, OrderStatus.DELIVERED)) {
            service.supplierUpdateStatus(order.getId(), supplierUser, next, null);
            assertEquals(next, order.getStatus());
        }
    }

    // ── Mixed baskets ────────────────────────────────────────────────────────

    @Test
    void oneLineDoesNotMoveAnOrderThatIsNotAllTheirs() {
        // One cheap supplier line used to be enough to walk a basket of platform stock out of the door.
        paidOrder();
        order.getItems().add(line(null));

        var refused = assertThrows(IllegalStateException.class,
                () -> service.supplierUpdateStatus(order.getId(), supplierUser, OrderStatus.PACKAGING, null));

        assertEquals(OrderStatus.PAID, order.getStatus());
        assertTrue(refused.getMessage().contains("other sellers"),
                "it has to say why: the supplier is shown this message, unlike a 403");
    }

    @Test
    void anotherSuppliersLineBlocksTheMoveToo() {
        paidOrder();
        order.getItems().add(line(UUID.randomUUID()));

        assertThrows(IllegalStateException.class,
                () -> service.supplierUpdateStatus(order.getId(), supplierUser, OrderStatus.PACKAGING, null));
    }

    // ── Staff ────────────────────────────────────────────────────────────────

    @Test
    void staffWithStatusPermissionCannotMarkAnOrderPaid() {
        signedInAs("ROLE_ADMIN", "order:status:update");

        assertThrows(AccessDeniedException.class,
                () -> service.adminUpdateStatus(order.getId(), UUID.randomUUID(), statusTo(OrderStatus.PAID)));

        assertNothingMoved(OrderStatus.PENDING_PAYMENT);
    }

    @Test
    void aSuperadminCanStillCorrectABankTransferByHand() {
        signedInAs("ROLE_SUPERADMIN");
        AdminStatusUpdateRequest request = statusTo(OrderStatus.PAID);
        request.setNotes("Bank transfer ref 4471 received");

        service.adminUpdateStatus(order.getId(), UUID.randomUUID(), request);

        assertEquals(OrderStatus.PAID, order.getStatus());
        assertNotNull(order.getPaidAt());
        OrderTrackingEvent event = order.getTrackingHistory().get(order.getTrackingHistory().size() - 1);
        assertEquals("Bank transfer ref 4471 received", event.getNotes(), "the correction leaves a record");
    }

    @Test
    void staffStillMoveFulfilmentAsBefore() {
        signedInAs("ROLE_ADMIN");
        paidOrder();

        service.adminUpdateStatus(order.getId(), UUID.randomUUID(), statusTo(OrderStatus.PACKAGING));

        assertEquals(OrderStatus.PACKAGING, order.getStatus());
    }

    // ── The tracking path ────────────────────────────────────────────────────

    @Test
    void theTrackingPathNeverSetsPaidEvenForASuperadmin() {
        signedInAs("ROLE_SUPERADMIN");

        assertThrows(IllegalArgumentException.class,
                () -> service.adminAddTracking(order.getId(), UUID.randomUUID(), trackingTo(OrderStatus.PAID)));

        assertNothingMoved(OrderStatus.PENDING_PAYMENT);
    }

    @Test
    void theTrackingPathCannotCancelBecauseItRunsNoneOfTheCancellationEffects() {
        // No refund, no credit returned, no courier stopped. Cancelling here left paid orders dead.
        paidOrder();

        assertThrows(IllegalArgumentException.class, () -> service.adminAddTracking(
                order.getId(), UUID.randomUUID(), trackingTo(OrderStatus.CANCELLED)));

        assertEquals(OrderStatus.PAID, order.getStatus());
    }

    @Test
    void theTrackingPathStillRecordsFulfilment() {
        paidOrder();

        service.adminAddTracking(order.getId(), UUID.randomUUID(), trackingTo(OrderStatus.PACKAGING));

        assertEquals(OrderStatus.PACKAGING, order.getStatus());
    }

    // ── The payout ───────────────────────────────────────────────────────────

    private static String payoutQuery() throws Exception {
        return OrderItemRepository.class.getMethod("findPayoutEligibleBySupplierId", UUID.class)
                .getAnnotation(Query.class).value().replaceAll("\\s+", " ");
    }

    @Test
    void aPayoutNeedsMoneyToHaveArrivedNotJustADelivery() throws Exception {
        // SupplierPayoutMoneyReceivedIT runs this against Postgres; this keeps the rule in the unit run.
        String query = payoutQuery();

        assertTrue(query.contains("o.codCollectedAt IS NOT NULL"), "a cash order pays out once cash is booked");
        assertTrue(query.contains("o.paidAt IS NOT NULL"), "any other order pays out once it was paid");
        assertTrue(query.contains("q.paymentVerifiedAt IS NOT NULL"),
                "a B2B bank transfer verified before paidAt was stamped still counts as money received");
    }

    // ── The bank transfer flow is one of the routes that remain ───────────────

    @Test
    void verifyingABankTransferStampsWhenTheMoneyArrived() {
        // It set PAID and nothing else, so isMoneyCollected() said no for money the bank had confirmed.
        B2bQuoteRepository quotes = mock(B2bQuoteRepository.class);
        OrderRepository orders = mock(OrderRepository.class);
        B2bQuote quote = new B2bQuote();
        quote.setStatus(B2bQuoteStatus.AWAITING_PAYMENT_VERIFICATION);
        quote.setOrderId(order.getId());
        UUID quoteId = UUID.randomUUID();
        when(quotes.findById(quoteId)).thenReturn(Optional.of(quote));
        when(quotes.save(any(B2bQuote.class))).thenAnswer(call -> call.getArgument(0));
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));
        B2bQuoteService b2b = quoteServiceWith(quotes, orders);

        try {
            b2b.verifyBankTransfer(UUID.randomUUID(), quoteId);
        } catch (RuntimeException afterTheMoneyStep) {
            // The email and response steps need collaborators this test does not stand up; the
            // assertions below are about what happened before them.
        }

        assertEquals(OrderStatus.PAID, order.getStatus());
        assertNotNull(order.getPaidAt());
        assertTrue(order.isMoneyCollected());
    }

    private static B2bQuoteService quoteServiceWith(B2bQuoteRepository quotes, OrderRepository orders) {
        Constructor<?> ctor = B2bQuoteService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        Object[] args = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            args[i] = types[i] == B2bQuoteRepository.class ? quotes
                    : types[i] == OrderRepository.class ? orders
                    : mock(types[i]);
        }
        try {
            return (B2bQuoteService) ctor.newInstance(args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
