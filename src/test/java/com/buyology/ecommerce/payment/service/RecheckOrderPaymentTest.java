package com.buyology.ecommerce.payment.service;

import com.buyology.ecommerce.order.event.PaymentFailedEvent;
import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import com.buyology.ecommerce.order.repository.OrderRepository;
import org.springframework.beans.factory.ObjectProvider;
import com.buyology.ecommerce.order.event.PaymentSucceededEvent;
import com.buyology.ecommerce.payment.domain.PaymentProvider;
import com.buyology.ecommerce.payment.domain.PaymentTransaction;
import com.buyology.ecommerce.payment.enums.PaymentMethodType;
import com.buyology.ecommerce.payment.enums.PaymentPurpose;
import com.buyology.ecommerce.payment.enums.PaymentStatus;
import com.buyology.ecommerce.payment.exception.PaymentGatewayException;
import com.buyology.ecommerce.payment.repository.PaymentProviderRepository;
import com.buyology.ecommerce.payment.repository.PaymentTransactionRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Constructor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/**
 * Pins the settlement of a payment that no Paymob callback ever reached us about — the Tabby and
 * Tamara case.
 *
 * <p>Paymob showed these payments as paid while the order sat in PENDING_PAYMENT. No callback had
 * arrived, so we never learned Paymob's transaction id, and the automatic sweep asked Paymob by our
 * own reference only, which found nothing. Staff typed the id in by hand. The sweep now asks by
 * Paymob's own order id, which we store for every attempt.
 */
class RecheckOrderPaymentTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final UUID ORDER = UUID.fromString("0a0b0c0d-0000-4000-8000-000000000001");
    private static final long PAYMOB_ORDER = 412345678L;

    private final Object[] mocks;
    private final PaymentService service;
    private final PaymentTransactionRepository txRepo;
    private final PaymobClient paymob;
    private final ApplicationEventPublisher events;
    private final EntityManager em = mock(EntityManager.class);
    private final OrderRepository orders = mock(OrderRepository.class);
    private final List<PaymentTransaction> attempts = new ArrayList<>();

    RecheckOrderPaymentTest() {
        Constructor<?> ctor = PaymentService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        mocks = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            mocks[i] = types[i].isPrimitive()
                    ? java.lang.reflect.Array.get(java.lang.reflect.Array.newInstance(types[i], 1), 0)
                    : types[i] == ObjectMapper.class ? JSON : mock(types[i]);
        }
        try {
            service = (PaymentService) ctor.newInstance(mocks);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        ReflectionTestUtils.setField(service, "entityManager", em);
        txRepo = firstOfType(PaymentTransactionRepository.class);
        paymob = firstOfType(PaymobClient.class);
        events = firstOfType(ApplicationEventPublisher.class);

        PaymentProvider provider = new PaymentProvider();
        provider.setApiKey("api-key");
        provider.setSecretKey("secret");
        provider.setBaseUrl("https://uae.paymob.com");
        when(firstOfType(PaymentProviderRepository.class).findFirstByIsActiveTrue()).thenReturn(Optional.of(provider));
        when(txRepo.findAllByAppOrderId(ORDER)).thenReturn(attempts);
        when(txRepo.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        @SuppressWarnings("unchecked")
        ObjectProvider<OrderRepository> orderProvider = (ObjectProvider<OrderRepository>) ReflectionTestUtils.getField(service, "orderRepoProvider");
        when(orderProvider.getIfAvailable()).thenReturn(orders);
        when(orderProvider.getObject()).thenReturn(orders);
    }

    @SuppressWarnings("unchecked")
    private <T> T firstOfType(Class<T> type) {
        for (Object m : mocks) {
            if (type.isInstance(m)) return (T) m;
        }
        throw new IllegalStateException("no ctor param of type " + type);
    }

    private PaymentTransaction attempt(PaymentMethodType method, Long paymobOrderId, Instant createdAt) {
        PaymentTransaction tx = new PaymentTransaction();
        tx.setId(UUID.randomUUID());
        tx.setMerchantOrderId(tx.getId().toString());
        tx.setAppOrderId(ORDER);
        tx.setPurpose(PaymentPurpose.ORDER);
        tx.setMethodType(method);
        tx.setStatus(PaymentStatus.PENDING);
        tx.setAmountCents(1_899_00L);
        tx.setCurrency("AED");
        tx.setPaymobOrderId(paymobOrderId);
        ReflectionTestUtils.setField(tx, "createdAt", createdAt);
        attempts.add(tx);
        return tx;
    }

    private static JsonNode paymob(long txnId, long orderId, String moid, boolean success, boolean pending,
                                   long cents) throws Exception {
        return JSON.readTree("{\"id\":" + txnId + ",\"success\":" + success + ",\"pending\":" + pending
                + ",\"amount_cents\":" + cents + ",\"currency\":\"AED\",\"is_refunded\":false,\"is_voided\":false,"
                + "\"order\":{\"id\":" + orderId + (moid == null ? "" : ",\"merchant_order_id\":\"" + moid + "\"")
                + "}}");
    }

    private long publishedSuccesses() {
        return mockingDetails(events).getInvocations().stream()
                .filter(i -> i.getArguments().length == 1 && i.getArguments()[0] instanceof PaymentSucceededEvent)
                .count();
    }

    // ── The case that was stuck ──────────────────────────────────────────────

    @Test
    void aTabbyPaymentNoCallbackReachedIsFoundByPaymobsOrderIdAndSettled() throws Exception {
        PaymentTransaction tabby = attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        // Paymob never stored our reference (moid null) — only its own order id ties it to us.
        when(paymob.inquireTransaction("api-key", "https://uae.paymob.com", PAYMOB_ORDER, tabby.getMerchantOrderId()))
                .thenReturn(paymob(31723298L, PAYMOB_ORDER, null, true, false, 1_899_00L));

        PaymentService.RecheckResult result = service.recheckOrderPayment(ORDER, null);

        assertTrue(result.settled(), result.message());
        assertEquals(PaymentStatus.SUCCESS, tabby.getStatus());
        assertEquals(31723298L, tabby.getPaymobTransactionId());
        assertEquals(1, publishedSuccesses(), "the order is marked paid exactly once");
        verify(em).refresh(tabby, LockModeType.PESSIMISTIC_WRITE);
    }

    @Test
    void anAttemptWithNoPaymobOrderIdFallsBackToOurReference() throws Exception {
        PaymentTransaction tamara = attempt(PaymentMethodType.TAMARA, null, Instant.now());
        when(paymob.inquireTransaction(anyString(), anyString(), isNull(), eq(tamara.getMerchantOrderId())))
                .thenReturn(paymob(555L, 9L, tamara.getMerchantOrderId(), true, false, 1_899_00L));

        assertTrue(service.recheckOrderPayment(ORDER, null).settled());
    }

    @Test
    void ourReferenceIsOnlyAskedWhenPaymobsOrderIdIsUnknown() {
        // Asking by our reference on top of the order id found nothing and doubled every lookup.
        attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        when(paymob.inquireTransaction(anyString(), anyString(), eq(PAYMOB_ORDER), anyString())).thenReturn(null);

        PaymentService.RecheckResult result = service.recheckOrderPayment(ORDER, null);

        assertFalse(result.settled());
        assertFalse(result.gatewayUnreachable(), "an ordinary abandoned checkout");
        verify(paymob, never()).inquireTransaction(anyString(), anyString(), isNull(), anyString());
    }

    @Test
    void aFailedLookupIsReportedEvenWhenAnOlderAttemptWasSimplyAbandoned() {
        attempt(PaymentMethodType.CARD, 222L, Instant.now().minusSeconds(900));
        attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        when(paymob.inquireTransaction(anyString(), anyString(), eq(PAYMOB_ORDER), anyString()))
                .thenThrow(new PaymentGatewayException("Payment provider rejected the request (503)", null));
        when(paymob.inquireTransaction(anyString(), anyString(), eq(222L), anyString())).thenReturn(null);

        assertTrue(service.recheckOrderPayment(ORDER, null).gatewayUnreachable(),
                "the older attempt's 'not found' must not hide that Paymob could not be asked");
    }

    @Test
    void aPaymentAlreadyRecordedAsPendingIsNotRewritten() throws Exception {
        PaymentTransaction tabby = attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        tabby.setStatus(PaymentStatus.PROCESSING);
        tabby.setPaymobTransactionId(100L);
        when(paymob.getTransaction(anyString(), anyString(), anyString(), eq("100")))
                .thenReturn(paymob(100L, PAYMOB_ORDER, null, false, true, 1_899_00L));

        service.recheckOrderPayment(ORDER, null);

        verify(em, never()).refresh(any(), any(LockModeType.class));
        verify(txRepo, never()).saveAndFlush(any());
    }

    @Test
    void thePaidAttemptSettlesEvenWhenANewerOneWasAbandoned() throws Exception {
        // A Tabby payment, then the customer reloaded and opened a second attempt they never paid.
        PaymentTransaction paid = attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now().minusSeconds(600));
        attempt(PaymentMethodType.CARD, 999L, Instant.now());
        when(paymob.inquireTransaction(anyString(), anyString(), eq(999L), anyString())).thenReturn(null);
        when(paymob.inquireTransaction(anyString(), anyString(), isNull(), anyString())).thenReturn(null);
        when(paymob.inquireTransaction(anyString(), anyString(), eq(PAYMOB_ORDER), anyString()))
                .thenReturn(paymob(31723298L, PAYMOB_ORDER, null, true, false, 1_899_00L));

        assertTrue(service.recheckOrderPayment(ORDER, null).settled());
        assertEquals(PaymentStatus.SUCCESS, paid.getStatus());
    }

    @Test
    void aPendingApprovalIsRecordedWithItsIdAndPublishesNothing() throws Exception {
        PaymentTransaction tabby = attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        when(paymob.inquireTransaction(anyString(), anyString(), eq(PAYMOB_ORDER), anyString()))
                .thenReturn(paymob(31723298L, PAYMOB_ORDER, null, false, true, 1_899_00L));

        PaymentService.RecheckResult result = service.recheckOrderPayment(ORDER, null);

        assertFalse(result.settled());
        assertEquals(PaymentStatus.PROCESSING, tabby.getStatus());
        assertEquals(31723298L, tabby.getPaymobTransactionId(), "next time the id is asked about directly");
        verifyNoInteractions(events);
    }

    @Test
    void aStoredPendingIdIsCheckedAgainstTheOrderToo() throws Exception {
        // The instalment captured as a separate transaction under the same Paymob order.
        PaymentTransaction tabby = attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        tabby.setStatus(PaymentStatus.PROCESSING);
        tabby.setPaymobTransactionId(100L);
        when(paymob.getTransaction("secret", "api-key", "https://uae.paymob.com", "100"))
                .thenReturn(paymob(100L, PAYMOB_ORDER, null, false, true, 1_899_00L));
        when(paymob.inquireTransaction("api-key", "https://uae.paymob.com", PAYMOB_ORDER, null))
                .thenReturn(paymob(101L, PAYMOB_ORDER, null, true, false, 1_899_00L));

        assertTrue(service.recheckOrderPayment(ORDER, null).settled());
        assertEquals(101L, tabby.getPaymobTransactionId());
    }

    // ── What it must never do on its own ─────────────────────────────────────

    @Test
    void anUntypedRecheckNeverFailsAnAttempt() throws Exception {
        // Failing an order releases its promo code and ends it; only an admin naming the exact
        // transaction may do that.
        PaymentTransaction card = attempt(PaymentMethodType.CARD, PAYMOB_ORDER, Instant.now());
        when(paymob.inquireTransaction(anyString(), anyString(), eq(PAYMOB_ORDER), anyString()))
                .thenReturn(paymob(7L, PAYMOB_ORDER, null, false, false, 1_899_00L));

        assertFalse(service.recheckOrderPayment(ORDER, null).settled());
        assertEquals(PaymentStatus.PENDING, card.getStatus());
        verifyNoInteractions(events);
    }

    @Test
    void aPaymentForADifferentAmountIsNotSettledNorFailed() throws Exception {
        PaymentTransaction tabby = attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        when(paymob.inquireTransaction(anyString(), anyString(), eq(PAYMOB_ORDER), anyString()))
                .thenReturn(paymob(8L, PAYMOB_ORDER, null, true, false, 100L));

        assertFalse(service.recheckOrderPayment(ORDER, null).settled());
        assertEquals(PaymentStatus.PENDING, tabby.getStatus());
        verifyNoInteractions(events);
    }

    @Test
    void aReplyNamingAnotherOrderIsRefused() throws Exception {
        PaymentTransaction tabby = attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        when(paymob.inquireTransaction(anyString(), anyString(), eq(PAYMOB_ORDER), anyString()))
                .thenReturn(paymob(9L, 777L, "someone-elses-reference", true, false, 1_899_00L));

        PaymentService.RecheckResult result = service.recheckOrderPayment(ORDER, null);

        assertFalse(result.settled());
        assertTrue(result.message().contains("different order"), result.message());
        assertEquals(PaymentStatus.PENDING, tabby.getStatus());
    }

    @Test
    void aRefundedPaymentIsNeverGroundsForMarkingAnOrderPaid() throws Exception {
        attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        JsonNode refunded = JSON.readTree("{\"id\":10,\"success\":true,\"pending\":false,\"amount_cents\":189900,"
                + "\"currency\":\"AED\",\"is_refunded\":true,\"order\":{\"id\":" + PAYMOB_ORDER + "}}");
        when(paymob.inquireTransaction(anyString(), anyString(), eq(PAYMOB_ORDER), anyString())).thenReturn(refunded);

        assertFalse(service.recheckOrderPayment(ORDER, null).settled());
        verifyNoInteractions(events);
    }

    @Test
    void aLookupThatFailsSaysSoInsteadOfCallingTheCheckoutAbandoned() {
        attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        when(paymob.inquireTransaction(anyString(), anyString(), eq(PAYMOB_ORDER), anyString()))
                .thenThrow(new PaymentGatewayException("Payment provider rejected the request (401)", null));

        PaymentService.RecheckResult result = service.recheckOrderPayment(ORDER, null);

        assertFalse(result.settled());
        assertTrue(result.gatewayUnreachable(), "the sweep logs this loudly");
        assertTrue(result.message().contains("did not answer"), result.message());
    }

    @Test
    void theOtherReplicaSettlingItFirstMeansNothingIsPublishedTwice() throws Exception {
        PaymentTransaction tabby = attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        when(paymob.inquireTransaction(anyString(), anyString(), eq(PAYMOB_ORDER), anyString()))
                .thenReturn(paymob(31723298L, PAYMOB_ORDER, null, true, false, 1_899_00L));
        // By the time we hold the row lock, the webhook (or the other replica) has settled it.
        doAnswer(inv -> {
            tabby.setStatus(PaymentStatus.SUCCESS);
            return null;
        }).when(em).refresh(tabby, LockModeType.PESSIMISTIC_WRITE);

        assertTrue(service.recheckOrderPayment(ORDER, null).settled());
        verifyNoInteractions(events);
    }

    // ── The admin's typed id ─────────────────────────────────────────────────

    @Test
    void aTypedIdIsHonouredEvenWhenAnIdIsStoredAndSettlesTheAttemptItBelongsTo() throws Exception {
        PaymentTransaction card = attempt(PaymentMethodType.CARD, 111L, Instant.now());
        card.setPaymobTransactionId(5L);
        PaymentTransaction tabby = attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now().minusSeconds(60));
        when(paymob.getTransaction(anyString(), anyString(), anyString(), eq("31723298")))
                .thenReturn(paymob(31723298L, PAYMOB_ORDER, null, true, false, 1_899_00L));

        assertTrue(service.recheckOrderPayment(ORDER, " 31723298 ").settled());
        assertEquals(PaymentStatus.SUCCESS, tabby.getStatus());
        assertEquals(PaymentStatus.PENDING, card.getStatus());
    }

    @Test
    void aDeclinedSiblingPastedByHandCannotFailAPaymentThatIsGoingThrough() throws Exception {
        // A card was declined, then Tabby approved under the same Paymob order. Staff paste the
        // declined row off Paymob's order page.
        PaymentTransaction tabby = attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        tabby.setStatus(PaymentStatus.PROCESSING);
        tabby.setPaymobTransactionId(100L);
        when(paymob.getTransaction(anyString(), anyString(), anyString(), eq("12")))
                .thenReturn(paymob(12L, PAYMOB_ORDER, null, false, false, 1_899_00L));

        PaymentService.RecheckResult result = service.recheckOrderPayment(ORDER, "12");

        assertEquals(PaymentStatus.PROCESSING, tabby.getStatus());
        assertEquals(100L, tabby.getPaymobTransactionId());
        assertTrue(result.message().contains("recorded under transaction 100"), result.message());
        verifyNoInteractions(events);
    }

    @Test
    void aDeclineWithAnApprovalUnderTheSameOrderSettlesTheApproval() throws Exception {
        PaymentTransaction tabby = attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        when(paymob.getTransaction(anyString(), anyString(), anyString(), eq("12")))
                .thenReturn(paymob(12L, PAYMOB_ORDER, null, false, false, 1_899_00L));
        when(paymob.inquireTransaction("api-key", "https://uae.paymob.com", PAYMOB_ORDER, null))
                .thenReturn(paymob(31723298L, PAYMOB_ORDER, null, true, false, 1_899_00L));

        assertTrue(service.recheckOrderPayment(ORDER, "12").settled());
        assertEquals(PaymentStatus.SUCCESS, tabby.getStatus());
        assertEquals(31723298L, tabby.getPaymobTransactionId());
    }

    @Test
    void aTypedPaidPaymentForTheWrongAmountIsRefusedNotFailed() throws Exception {
        PaymentTransaction card = attempt(PaymentMethodType.CARD, PAYMOB_ORDER, Instant.now());
        when(paymob.getTransaction(anyString(), anyString(), anyString(), eq("13")))
                .thenReturn(paymob(13L, PAYMOB_ORDER, null, true, false, 500L));

        assertFalse(service.recheckOrderPayment(ORDER, "13").settled());
        assertEquals(PaymentStatus.PENDING, card.getStatus());
        verifyNoInteractions(events);
    }

    @Test
    void aTypedIdThatNamesNoAttemptOfThisOrderIsRefused() throws Exception {
        // Another customer's payment of the same price: the money guard alone would accept it.
        PaymentTransaction card = attempt(PaymentMethodType.CARD, PAYMOB_ORDER, Instant.now());
        when(paymob.getTransaction(anyString(), anyString(), anyString(), eq("14")))
                .thenReturn(paymob(14L, 999_999L, null, true, false, 1_899_00L));

        PaymentService.RecheckResult result = service.recheckOrderPayment(ORDER, "14");

        assertFalse(result.settled());
        assertEquals(PaymentStatus.PENDING, card.getStatus());
        assertTrue(result.message().contains("does not name any payment attempt"), result.message());
    }

    @Test
    void aTypedIdForAFailedPaymentStillFailsIt() throws Exception {
        // An admin naming the exact transaction keeps the full behaviour.
        PaymentTransaction card = attempt(PaymentMethodType.CARD, PAYMOB_ORDER, Instant.now());
        when(paymob.getTransaction(anyString(), anyString(), anyString(), eq("12")))
                .thenReturn(paymob(12L, PAYMOB_ORDER, null, false, false, 1_899_00L));

        service.recheckOrderPayment(ORDER, "12");

        assertEquals(PaymentStatus.FAILED, card.getStatus());
        verify(events).publishEvent(any(PaymentFailedEvent.class));
    }

    @Test
    void anOrderAlreadyPaidIsLeftAlone() {
        PaymentTransaction tabby = attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        tabby.setStatus(PaymentStatus.SUCCESS);

        assertTrue(service.recheckOrderPayment(ORDER, null).settled());
        verifyNoInteractions(paymob);
    }
    private void pendingOrder() {
        Order order = new Order();
        order.setId(ORDER);
        order.setStatus(OrderStatus.PENDING_PAYMENT);
        when(orders.findById(ORDER)).thenReturn(Optional.of(order));
    }

    private PaymentTransaction matchedLookup(JsonNode reply) {
        PaymentTransaction tx = attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        when(txRepo.findByPaymobOrderId(PAYMOB_ORDER)).thenReturn(Optional.of(tx));
        when(paymob.getTransaction("secret", "api-key", "https://uae.paymob.com", "36914143")).thenReturn(reply);
        pendingOrder();
        return tx;
    }

    @Test
    void successfulPaymentWithPendingOrderRetriesItsLostSettlementEvent() {
        PaymentTransaction tx = attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        tx.setStatus(PaymentStatus.SUCCESS);
        pendingOrder();
        assertTrue(service.recheckOrderPayment(ORDER, null).settled());
        assertEquals(1, publishedSuccesses());
        verifyNoInteractions(paymob);
    }

    @Test
    void alreadyAppliedSuccessfulPaymentDoesNotDispatchAgain() {
        PaymentTransaction tx = attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        tx.setStatus(PaymentStatus.SUCCESS);
        Order order = new Order(); order.setStatus(OrderStatus.PAID);
        when(orders.findById(ORDER)).thenReturn(Optional.of(order));
        service.recheckOrderPayment(ORDER, null);
        assertEquals(0, publishedSuccesses());
    }

    @Test
    void transactionOnlyLookupFindsOrderWithoutCallbacksAndDoesNotMutateIt() throws Exception {
        PaymentTransaction tx = matchedLookup(paymob(36914143L, PAYMOB_ORDER, null, true, false, 189900));
        var result = service.lookupPaymobPayment(" #36914143 ");
        assertEquals(ORDER, result.orderId());
        assertTrue(result.gatewayPaid());
        assertTrue(result.canConfirm());
        assertEquals(PaymentStatus.PENDING, tx.getStatus());
        assertEquals(0, publishedSuccesses());
        verify(txRepo, never()).saveAndFlush(any());
    }

    @Test
    void confirmationRechecksAndSettlesTheMatchedOrder() throws Exception {
        PaymentTransaction tx = matchedLookup(paymob(36914143L, PAYMOB_ORDER, null, true, false, 189900));
        assertTrue(service.confirmPaymobPayment("#36914143", ORDER).settled());
        assertEquals(PaymentStatus.SUCCESS, tx.getStatus());
        assertEquals(1, publishedSuccesses());
    }

    @Test
    void confirmationCannotUseAnotherOrdersTransaction() throws Exception {
        matchedLookup(paymob(36914143L, PAYMOB_ORDER, null, true, false, 189900));
        assertThrows(IllegalArgumentException.class, () -> service.confirmPaymobPayment("36914143", UUID.randomUUID()));
        assertEquals(0, publishedSuccesses());
    }

    @Test
    void lookupRefusesWrongAmountOrCurrency() throws Exception {
        JsonNode reply = paymob(36914143L, PAYMOB_ORDER, null, true, false, 1);
        matchedLookup(reply);
        assertFalse(service.lookupPaymobPayment("36914143").canConfirm());
        ((com.fasterxml.jackson.databind.node.ObjectNode) reply).put("amount_cents", 189900).put("currency", "EGP");
        assertFalse(service.lookupPaymobPayment("36914143").canConfirm());
        assertEquals(0, publishedSuccesses());
    }

    @Test
    void lookupRefusesRefundedVoidedAndPendingPayments() throws Exception {
        for (String flag : List.of("is_refunded", "is_voided", "is_refund", "is_void", "pending", "is_auth")) {
            JsonNode reply = paymob(36914143L, PAYMOB_ORDER, null, true, false, 189900);
            ((com.fasterxml.jackson.databind.node.ObjectNode) reply).put(flag, true);
            matchedLookup(reply);
            assertFalse(service.lookupPaymobPayment("36914143").canConfirm(), flag);
        }
        assertEquals(0, publishedSuccesses());
    }

    @Test
    void lookupDoesNotInventAnOrderWhenNoAttemptMatches() throws Exception {
        when(paymob.getTransaction(anyString(), anyString(), anyString(), eq("36914143")))
                .thenReturn(paymob(36914143L, PAYMOB_ORDER, null, true, false, 189900));
        var result = service.lookupPaymobPayment("36914143");
        assertNull(result.orderId());
        assertFalse(result.canConfirm());
        assertEquals(0, publishedSuccesses());
    }

    @Test
    void failedAttemptCanBeRecoveredOnlyWhenGatewayConfirmsSuccess() throws Exception {
        PaymentTransaction tx = matchedLookup(paymob(36914143L, PAYMOB_ORDER, null, true, false, 189900));
        tx.setStatus(PaymentStatus.FAILED);
        tx.setFailureReason("Earlier card decline");
        assertTrue(service.confirmPaymobPayment("36914143", ORDER).settled());
        assertEquals(PaymentStatus.SUCCESS, tx.getStatus());
        assertNull(tx.getFailureReason());
        assertEquals(1, publishedSuccesses());
    }

    @Test
    void cancelledOrRefundedAttemptsCannotBeRecovered() throws Exception {
        PaymentTransaction tx = matchedLookup(paymob(36914143L, PAYMOB_ORDER, null, true, false, 189900));
        for (PaymentStatus status : List.of(PaymentStatus.CANCELLED, PaymentStatus.REFUNDED, PaymentStatus.PARTIALLY_REFUNDED)) {
            tx.setStatus(status);
            assertFalse(service.lookupPaymobPayment("36914143").canConfirm());
            assertFalse(service.confirmPaymobPayment("36914143", ORDER).settled());
            assertEquals(status, tx.getStatus());
        }
        assertEquals(0, publishedSuccesses());
    }

    @Test
    void cancelledOrderIsNotSilentlyRevived() throws Exception {
        matchedLookup(paymob(36914143L, PAYMOB_ORDER, null, true, false, 189900));
        Order order = new Order(); order.setStatus(OrderStatus.CANCELLED);
        when(orders.findById(ORDER)).thenReturn(Optional.of(order));
        assertFalse(service.lookupPaymobPayment("36914143").canConfirm());
        assertFalse(service.confirmPaymobPayment("36914143", ORDER).settled());
        assertEquals(0, publishedSuccesses());
    }

    @Test
    void numericIdsAreValidatedBeforeCallingGateway() {
        for (String id : List.of("", "../other", "0", "-1", "36914143?other=1", "999999999999999999999")) {
            assertThrows(IllegalArgumentException.class, () -> service.lookupPaymobPayment(id));
        }
        verifyNoInteractions(paymob);
    }

    @Test
    void eachAutomaticLookupRotatesTheAttemptOutOfTheFrontOfTheSweep() throws Exception {
        PaymentTransaction tx = attempt(PaymentMethodType.TABBY, PAYMOB_ORDER, Instant.now());
        when(paymob.inquireTransaction(anyString(), anyString(), eq(PAYMOB_ORDER), anyString())).thenReturn(null);
        service.recheckOrderPayment(ORDER, null);
        verify(txRepo).markGatewayChecked(eq(tx.getId()), any(Instant.class));
    }

    @Test
    void gatewayAuthorizationAloneCannotSettleAnOrder() throws Exception {
        JsonNode reply = paymob(36914143L, PAYMOB_ORDER, null, true, false, 189900);
        ((com.fasterxml.jackson.databind.node.ObjectNode) reply).put("is_auth", true);
        PaymentTransaction tx = matchedLookup(reply);
        assertFalse(service.recheckOrderPayment(ORDER, "36914143").settled());
        assertEquals(PaymentStatus.PENDING, tx.getStatus());
        assertEquals(0, publishedSuccesses());
    }

    @Test
    void missingAttemptMessageDoesNotClaimTheCustomerHasNotPaid() {
        var result = service.recheckOrderPayment(ORDER, null);
        assertFalse(result.settled());
        assertTrue(result.message().contains("does not prove"));
        assertTrue(result.message().contains("Payment verification"));
        verifyNoInteractions(paymob);
    }

    @Test
    void typedTransactionWithoutOrderAttemptsStillQueriesPaymobAndIdentifiesItsRealOrder() throws Exception {
        PaymentTransaction tx = matchedLookup(paymob(36914143L, PAYMOB_ORDER, null, true, false, 189900));
        UUID realOrder = UUID.randomUUID(); tx.setAppOrderId(realOrder); attempts.clear();
        var result = service.recheckOrderPayment(ORDER, "#36914143");
        assertFalse(result.settled());
        assertTrue(result.message().contains(realOrder.toString()));
        assertTrue(result.message().contains("not this order"));
        assertEquals(0, publishedSuccesses());
    }

    @Test
    void numericGatewayOrderAndExtrasReferenceCanFindAnExistingAttempt() throws Exception {
        JsonNode reply = JSON.readTree("{\"id\":36914143,\"success\":true,\"pending\":false,\"amount_cents\":189900,\"currency\":\"AED\",\"order\":" + PAYMOB_ORDER + "}");
        matchedLookup(reply);
        assertTrue(service.lookupPaymobPayment("36914143").canConfirm());
        assertEquals(PAYMOB_ORDER + "",service.lookupPaymobPayment("36914143").evidence().orderId());
    }

    @Test
    void gatewayEvidenceShowsContactAndReferenceEvenWhenNoLocalPaymentMatches() throws Exception {
        JsonNode reply = JSON.readTree("{\"id\":36914143,\"success\":true,\"amount_cents\":99900,\"currency\":\"AED\",\"integration_id\":123,\"order\":{\"id\":456},\"payment_key_claims\":{\"extra\":{\"merchant_order_id\":\"external-reference\",\"platform\":\"other-channel\"},\"billing_data\":{\"phone_number\":\"+971501234567\",\"email\":\"buyer@example.com\"}}}");
        when(paymob.getTransaction(anyString(),anyString(),anyString(),eq("36914143"))).thenReturn(reply);
        var result = service.lookupPaymobPayment("36914143");
        assertFalse(result.canConfirm()); assertNull(result.orderId());
        assertEquals("456",result.evidence().orderId());
        assertEquals("external-reference",result.evidence().merchantReference());
        assertEquals("+971501234567",result.evidence().billingPhone());
        assertEquals("123",result.evidence().integrationId());
        assertEquals(0,publishedSuccesses());
    }

    @Test
    void extrasReferenceMatchesWithoutInferringAnOrderFromAmountOrPhone() throws Exception {
        PaymentTransaction tx = attempt(PaymentMethodType.TABBY,null,Instant.now());
        JsonNode reply = JSON.readTree("{\"id\":36914143,\"success\":true,\"pending\":false,\"amount_cents\":189900,\"currency\":\"AED\",\"payment_key_claims\":{\"extra\":{\"merchant_order_id\":\"" + tx.getMerchantOrderId() + "\"}}}");
        when(txRepo.findByMerchantOrderId(tx.getMerchantOrderId())).thenReturn(Optional.of(tx));
        when(paymob.getTransaction(anyString(),anyString(),anyString(),eq("36914143"))).thenReturn(reply);
        pendingOrder();
        assertTrue(service.lookupPaymobPayment("36914143").canConfirm());
    }

    @Test
    void unsignedReferenceCannotOverrideAConflictingPaymobOrderId() throws Exception {
        PaymentTransaction tx = attempt(PaymentMethodType.CARD,PAYMOB_ORDER,Instant.now());
        JsonNode reply = paymob(36914143L,999999L,tx.getMerchantOrderId(),true,false,189900);
        assertFalse(PaymentService.belongsByReference(tx,reply));
        assertNotNull(PaymentService.replyDoesNotBelong(tx,reply));
    }

    @Test
    void webhookFallsThroughAnUnknownMerchantReferenceToItsKnownSignedOrder() throws Exception {
        PaymentTransaction tx = attempt(PaymentMethodType.CARD,PAYMOB_ORDER,Instant.now());
        when(txRepo.findByPaymobOrderId(PAYMOB_ORDER)).thenReturn(Optional.of(tx));
        var reply = paymob(36914143L,PAYMOB_ORDER,"unrecognized-legacy-reference",true,false,189900);
        assertSame(tx,ReflectionTestUtils.invokeMethod(service,"resolveTransactionFromPayload",reply));
    }

    @Test
    void unresolvedSignedCallbackDoesNotConsumeItsSuccessEventAndCanResolveLater() throws Exception {
        PaymentProvider provider = new PaymentProvider(); provider.setHmacSecret("test-hmac-secret");
        when(firstOfType(PaymentProviderRepository.class).findFirstByIsActiveTrue()).thenReturn(Optional.of(provider));
        JsonNode reply = paymob(36914143L,PAYMOB_ORDER,null,true,false,189900);
        javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA512");
        mac.init(new javax.crypto.spec.SecretKeySpec("test-hmac-secret".getBytes(java.nio.charset.StandardCharsets.UTF_8),"HmacSHA512"));
        String signature = java.util.HexFormat.of().formatHex(mac.doFinal(PaymobHmacValidator.buildConcatString(reply).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var ledger = firstOfType(com.buyology.ecommerce.payment.repository.ProcessedWebhookEventRepository.class);
        when(ledger.claim(any(),any(),any())).thenReturn(1);
        service.handleWebhook(reply.toString(),signature);
        verify(ledger,never()).claim(any(),any(),any());
        PaymentTransaction tx = attempt(PaymentMethodType.CARD,PAYMOB_ORDER,Instant.now());
        when(txRepo.findByPaymobOrderId(PAYMOB_ORDER)).thenReturn(Optional.of(tx));
        // Paymob's own record is what settles it. The provider above carries only the HMAC secret.
        when(paymob.getTransaction(any(),any(),any(),eq("36914143"))).thenReturn(reply);
        service.handleWebhook(reply.toString(),signature);
        verify(ledger,times(1)).claim(any(),any(),any());
        assertEquals(PaymentStatus.SUCCESS,tx.getStatus());
        assertEquals(1,publishedSuccesses());
    }

    @Test
    void callbackCannotRepointUnsignedReferenceToAnotherLegacySamePriceAttempt() throws Exception {
        PaymentTransaction tx = attempt(PaymentMethodType.CARD,null,Instant.now());
        when(txRepo.findByMerchantOrderId(tx.getMerchantOrderId())).thenReturn(Optional.of(tx));
        JsonNode claimed = paymob(36914143L,PAYMOB_ORDER,tx.getMerchantOrderId(),true,false,189900);
        JsonNode actual = paymob(36914143L,PAYMOB_ORDER,"another-attempt-reference",true,false,189900);
        when(paymob.getTransaction("secret","api-key","https://uae.paymob.com","36914143")).thenReturn(actual);
        assertNull(ReflectionTestUtils.invokeMethod(service,"resolveTransactionFromPayload",claimed));
        assertEquals(PaymentStatus.PENDING,tx.getStatus());
        when(paymob.getTransaction("secret","api-key","https://uae.paymob.com","36914143")).thenReturn(claimed);
        assertSame(tx,ReflectionTestUtils.invokeMethod(service,"resolveTransactionFromPayload",claimed));
    }

    @Test
    void unsignedClaimOrderIdDoesNotCountAsTheCallbacksSignedOrderId() throws Exception {
        PaymentTransaction tx = attempt(PaymentMethodType.CARD,PAYMOB_ORDER,Instant.now());
        when(txRepo.findByPaymobOrderId(PAYMOB_ORDER)).thenReturn(Optional.of(tx));
        JsonNode claimed = JSON.readTree("{\"id\":36914143,\"payment_key_claims\":{\"order_id\":" + PAYMOB_ORDER + "}}");
        when(paymob.getTransaction(anyString(),anyString(),anyString(),eq("36914143")))
                .thenReturn(paymob(36914143L,999999L,"another-attempt",true,false,189900));
        assertNull(ReflectionTestUtils.invokeMethod(service,"resolveTransactionFromPayload",claimed));
    }

}
