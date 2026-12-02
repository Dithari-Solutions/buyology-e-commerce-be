package com.buyology.ecommerce.payment.service;

import com.buyology.ecommerce.payment.enums.PaymentAnomalyKind;
import com.buyology.ecommerce.payment.enums.PaymentStatus;
import com.buyology.ecommerce.payment.exception.PaymentGatewayException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.buyology.ecommerce.payment.service.PaymobCallbackFixture.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * The webhook, the sweep and the admin lookup must agree on what "paid" means.
 *
 * <p>The recovery paths already refused refunds, voids and bare authorizations, but the webhook read
 * only {@code success}. If a success callback was lost and support refunded the payment in Paymob's
 * dashboard, the refund's own callback could mark the order PAID and goods would ship for money
 * already returned.
 *
 * <p>The refund's callback shape is unverified with Paymob, so all four spellings are covered.
 */
class SharedPaidDefinitionTest {

    private final PaymobCallbackFixture f = new PaymobCallbackFixture();

    private void assertNeitherPaidNorFailed() {
        assertEquals(PaymentStatus.PENDING, f.tx.getStatus());
        assertEquals(0, f.paidEvents());
        assertEquals(0, f.failedEvents());
        verify(f.ledger, never()).claim(any(), any(), any());
    }

    private void assertReversalRecorded(String detectedBy) {
        verify(f.anomalies).recordAndAlert(eq(PaymentAnomalyKind.UNEXPECTED_ORDER_STATE), eq(f.tx), eq(ORDER),
                any(), anyString(), eq(detectedBy));
    }

    // ── Reversals ────────────────────────────────────────────────────────────

    @ParameterizedTest
    @ValueSource(strings = {"is_refund", "is_refunded", "is_void", "is_voided"})
    void aReversalCallbackCannotMarkAnUnsettledOrderPaid(String flag) {
        f.deliver(paidTransaction().put(flag, true));

        assertNeitherPaidNorFailed();
        assertReversalRecorded("WEBHOOK");
    }

    @Test
    void aReversalIsNoticedEvenWhenPaymobCannotBeAsked() {
        when(f.paymob.getTransaction(any(), any(), any(), any()))
                .thenThrow(new PaymentGatewayException("timed out", null));

        f.deliver(paidTransaction().put("is_refund", true));

        assertNeitherPaidNorFailed();
        assertReversalRecorded("WEBHOOK");
    }

    @Test
    void aReversalPaymobReportsCannotMarkAnUnsettledOrderPaidEither() {
        f.paymobAnswers(paidTransaction().put("is_refunded", true));

        f.deliver(paidTransaction());

        assertNeitherPaidNorFailed();
        assertReversalRecorded("WEBHOOK");
    }

    @Test
    void aReversalIsNeverQueuedForAnAutomaticRefund() {
        // The money has gone back already, so refunding it again would be the real loss.
        assertFalse(PaymentAnomalyKind.UNEXPECTED_ORDER_STATE.autoRefunds());
    }

    @Test
    void aSettledPaymentThatIsLaterRefundedRaisesNoAnomalyHere() {
        f.tx.setStatus(PaymentStatus.SUCCESS);

        f.deliver(paidTransaction().put("is_refund", true));

        verifyNoInteractions(f.anomalies);
    }

    @Test
    void theSweepRecordsAReversalToo() {
        when(f.paymob.inquireTransaction(anyString(), anyString(), eq(PAYMOB_ORDER), anyString()))
                .thenReturn(paidTransaction().put("is_refunded", true));

        assertFalse(f.service.recheckOrderPayment(ORDER, null).settled());

        assertReversalRecorded("RECHECK");
    }

    // ── Authorization without capture ────────────────────────────────────────

    @Test
    void anAuthorizationAloneCannotSettleNorFail() {
        f.deliver(paidTransaction().put("is_auth", true));

        assertNeitherPaidNorFailed();
        assertNull(f.tx.getPaymobTransactionId(),
                "held on the attempt, this id would hide the capture from the sweep's by-order lookup");
        verifyNoInteractions(f.anomalies);
    }

    @Test
    void aCapturedAuthorizationIsPaid() {
        var captured = paidTransaction().put("is_auth", true).put("is_capture", true);
        f.paymobAnswers(captured);

        f.deliver(captured);

        assertEquals(PaymentStatus.SUCCESS, f.tx.getStatus());
    }

    // ── The two clauses no stored payload has confirmed yet ──────────────────

    @Test
    void byDefaultSuccessBesidePendingStillSettlesAsItDoesToday() {
        var both = paidTransaction().put("pending", true);
        f.paymobAnswers(both);

        f.deliver(both);

        assertEquals(PaymentStatus.SUCCESS, f.tx.getStatus(),
                "a method reporting this shape must not stop being paid on an unverified assumption");
    }

    @Test
    void byDefaultATestModePaymentStillSettles() {
        var testMode = paidTransaction().put("is_live", false);
        f.paymobAnswers(testMode);

        f.deliver(testMode);

        assertEquals(PaymentStatus.SUCCESS, f.tx.getStatus(), "a test payment on production must keep working");
    }

    @Test
    void theStrictCheckRefusesSuccessBesidePendingOnTheWebhook() {
        when(f.properties.isStrictPaidCheck()).thenReturn(true);
        var both = paidTransaction().put("pending", true);
        f.paymobAnswers(both);

        f.deliver(both);

        assertNeitherPaidNorFailed();
    }

    @Test
    void theStrictCheckRefusesTestModeOnTheWebhook() {
        when(f.properties.isStrictPaidCheck()).thenReturn(true);
        var testMode = paidTransaction().put("is_live", false);
        f.paymobAnswers(testMode);

        f.deliver(testMode);

        assertNeitherPaidNorFailed();
    }

    @Test
    void theStrictCheckAppliesToTheSweep() {
        when(f.properties.isStrictPaidCheck()).thenReturn(true);
        when(f.paymob.inquireTransaction(anyString(), anyString(), eq(PAYMOB_ORDER), anyString()))
                .thenReturn(paidTransaction().put("is_live", false));

        assertFalse(f.service.recheckOrderPayment(ORDER, null).settled());

        assertEquals(PaymentStatus.PENDING, f.tx.getStatus());
        assertEquals(0, f.paidEvents());
    }

    @Test
    void theStrictCheckAcceptsAGenuineLivePayment() {
        when(f.properties.isStrictPaidCheck()).thenReturn(true);
        var live = paidTransaction().put("is_live", true);
        f.paymobAnswers(live);

        f.deliver(live);

        assertEquals(PaymentStatus.SUCCESS, f.tx.getStatus());
    }

    @Test
    void theStrictCheckDoesNotInventAFieldARedirectCannotCarry() {
        // The browser redirect has no is_live, and Paymob's own sample callback has none either.
        when(f.properties.isStrictPaidCheck()).thenReturn(true);
        f.paymobAnswers(paidTransaction());

        f.deliver(paidTransaction());

        assertEquals(PaymentStatus.SUCCESS, f.tx.getStatus());
    }
}
