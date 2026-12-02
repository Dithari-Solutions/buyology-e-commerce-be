package com.buyology.ecommerce.payment.service;

import com.buyology.ecommerce.payment.enums.PaymentPurpose;
import com.buyology.ecommerce.payment.enums.PaymentStatus;
import com.buyology.ecommerce.payment.event.RepairCourierFeePaidEvent;
import com.buyology.ecommerce.payment.exception.PaymentGatewayException;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static com.buyology.ecommerce.payment.service.PaymobCallbackFixture.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * A valid signature alone must not mark an order paid.
 *
 * <p>The HMAC secret may have leaked through git history, and whoever holds it can sign a success for
 * their own unpaid order. So a success callback is only a reason to ask Paymob, and Paymob's own
 * record of the transaction decides. If Paymob cannot be asked, the order waits: it is not paid, not
 * failed, and the event stays unclaimed so a redelivery or the settlement sweep can still finish it.
 */
class WebhookGatewayConfirmationTest {

    private final PaymobCallbackFixture f = new PaymobCallbackFixture();

    private void gatewayDown() {
        when(f.paymob.getTransaction(any(), any(), any(), any()))
                .thenThrow(new PaymentGatewayException("Could not reach the payment provider: timed out", null));
    }

    private void assertUntouched() {
        assertEquals(PaymentStatus.PENDING, f.tx.getStatus(), "neither paid nor failed");
        assertEquals(0, f.paidEvents());
        assertEquals(0, f.failedEvents());
        verify(f.ledger, never()).claim(any(), any(), any());
    }

    // ── What Paymob confirms ─────────────────────────────────────────────────

    @Test
    void aSuccessPaymobConfirmsSettlesTheOrderOnce() {
        f.paymobAnswers(paidTransaction());

        assertTrue(f.deliver(paidTransaction()));

        assertEquals(PaymentStatus.SUCCESS, f.tx.getStatus());
        assertEquals(PAYMOB_TXN, f.tx.getPaymobTransactionId());
        assertEquals(1, f.paidEvents());
        verify(f.paymob).getTransaction("secret", "api-key", "https://uae.paymob.com", String.valueOf(PAYMOB_TXN));
        verify(f.ledger).claim(any(), eq(PAYMOB_TXN + ":success"), any());
    }

    @Test
    void theCardShownIsStillRemembered() {
        f.paymobAnswers(paidTransaction());

        f.deliver(paidTransaction());

        assertEquals("2346", f.tx.getCardLast4());
        assertEquals("MasterCard", f.tx.getCardBrand());
    }

    @Test
    void aCourierFeeIsConfirmedTheSameWay() {
        UUID repair = UUID.randomUUID();
        f.tx.setPurpose(PaymentPurpose.REPAIR_COURIER_FEE);
        f.tx.setRepairId(repair);
        f.tx.setAppOrderId(null);
        f.paymobAnswers(paidTransaction());

        f.deliver(paidTransaction());

        assertEquals(PaymentStatus.SUCCESS, f.tx.getStatus());
        assertEquals(1, f.published(RepairCourierFeePaidEvent.class));
    }

    // ── What a forged or stale signature no longer does ──────────────────────

    @Test
    void aSignatureAloneCannotSettleWhatPaymobSaysIsUnpaid() {
        f.paymobAnswers(paidTransaction().put("success", false));

        f.deliver(paidTransaction());

        assertUntouched();
    }

    @Test
    void aSuccessPaymobHasNoRecordOfSettlesNothing() {
        f.paymobAnswers(null);

        f.deliver(paidTransaction());

        assertUntouched();
    }

    @Test
    void aReplyForAnotherTransactionSettlesNothing() {
        f.paymobAnswers(paidTransaction().put("id", PAYMOB_TXN + 1));

        f.deliver(paidTransaction());

        assertUntouched();
    }

    @Test
    void aReplyForAnotherPaymobOrderSettlesNothing() {
        var other = paidTransaction();
        other.putObject("order").put("id", 999999L);
        f.paymobAnswers(other);

        f.deliver(paidTransaction());

        assertUntouched();
    }

    @Test
    void aReplyThatNamesNoOrderCannotProveItBelongsHere() {
        var unattached = paidTransaction();
        unattached.remove("order");
        f.paymobAnswers(unattached);

        f.deliver(paidTransaction());

        assertUntouched();
    }

    @Test
    void aReplyForADifferentAmountOrCurrencySettlesNothing() {
        f.paymobAnswers(paidTransaction().put("amount_cents", 100));
        f.deliver(paidTransaction());
        assertUntouched();

        f.paymobAnswers(paidTransaction().put("currency", "USD"));
        f.deliver(paidTransaction());
        assertUntouched();
    }

    @Test
    void anEditedCallbackCannotFailAPaymentPaymobConfirms() {
        // The genuine transaction is for the right amount. A rewritten callback used to reach the
        // money check on its own numbers and mark the payment FAILED.
        var rewritten = paidTransaction().put("amount_cents", 50002026L);
        f.paymobAnswers(paidTransaction());

        f.deliver(rewritten);

        assertEquals(PaymentStatus.SUCCESS, f.tx.getStatus(), "Paymob's own record decides");
        assertEquals(1, f.paidEvents());
    }

    @Test
    void aSuccessWithNoTransactionIdCannotBeConfirmedSoSettlesNothing() {
        var noId = paidTransaction();
        noId.remove("id");
        noId.with("order").put("merchant_order_id", f.tx.getMerchantOrderId());

        f.deliver(noId);

        assertUntouched();
        verify(f.paymob, never()).getTransaction(any(), any(), any(), any());
    }

    // ── When Paymob cannot be asked ──────────────────────────────────────────

    @Test
    void anUnreachableGatewayLeavesTheOrderUnsettled() {
        gatewayDown();

        f.deliver(paidTransaction());

        assertUntouched();
    }

    @Test
    void anUnreachableGatewayAsksTheSenderToDeliverAgain() {
        gatewayDown();

        assertFalse(f.deliver(paidTransaction()));
    }

    @Test
    void anUnreachableGatewayLeavesAnAuditRowThatSaysWhy() {
        gatewayDown();

        f.deliver(paidTransaction());

        var stored = f.storedEvents();
        assertEquals(1, stored.size());
        assertFalse(stored.get(0).isProcessed());
        assertTrue(stored.get(0).getError().contains("Paymob could not be asked"), stored.get(0).getError());
        assertSame(f.tx, stored.get(0).getTransaction());
    }

    @Test
    void aRedeliveryAfterTheOutageSettlesTheOrder() {
        gatewayDown();
        f.deliver(paidTransaction());

        doReturn(paidTransaction()).when(f.paymob).getTransaction(any(), any(), any(), any());
        assertTrue(f.deliver(paidTransaction()));

        assertEquals(PaymentStatus.SUCCESS, f.tx.getStatus());
        assertEquals(1, f.paidEvents());
    }

    @Test
    void theSweepSettlesTheOrderOnceTheGatewayIsBack() {
        gatewayDown();
        f.deliver(paidTransaction());
        assertUntouched();

        // The sweep's own question, with no callback involved.
        when(f.paymob.inquireTransaction(anyString(), anyString(), eq(PAYMOB_ORDER), anyString()))
                .thenReturn(paidTransaction());
        assertTrue(f.service.recheckOrderPayment(ORDER, null).settled());

        assertEquals(PaymentStatus.SUCCESS, f.tx.getStatus());
        assertEquals(1, f.paidEvents());
    }

    // ── What must not get slower or change ───────────────────────────────────

    @Test
    void aSettledPaymentCostsNoGatewayCall() {
        f.tx.setStatus(PaymentStatus.SUCCESS);

        f.deliver(paidTransaction());

        verify(f.paymob, never()).getTransaction(any(), any(), any(), any());
        assertEquals(0, f.paidEvents());
    }

    @Test
    void aDeclineIsRecordedWithoutAskingAsBefore() {
        f.deliver(paidTransaction().put("success", false));

        assertEquals(PaymentStatus.FAILED, f.tx.getStatus());
        assertEquals(1, f.failedEvents());
        verify(f.paymob, never()).getTransaction(any(), any(), any(), any());
    }

    @Test
    void aPendingInstalmentIsRecordedWithoutAskingAsBefore() {
        f.deliver(paidTransaction().put("success", false).put("pending", true));

        assertEquals(PaymentStatus.PROCESSING, f.tx.getStatus());
        verify(f.paymob, never()).getTransaction(any(), any(), any(), any());
    }

    @Test
    void anInstalmentSettlesWhenItsSuccessFollowsThePendingCallback() {
        f.deliver(paidTransaction().put("success", false).put("pending", true));
        f.paymobAnswers(paidTransaction());

        assertTrue(f.deliver(paidTransaction()));

        assertEquals(PaymentStatus.SUCCESS, f.tx.getStatus());
        assertEquals(1, f.paidEvents());
    }

    @Test
    void noRowLockIsHeldWhileWaitingOnPaymob() {
        when(f.paymob.getTransaction(any(), any(), any(), any())).thenAnswer(inv -> {
            verify(f.entityManager, never()).refresh(any(), any(jakarta.persistence.LockModeType.class));
            return paidTransaction();
        });

        f.deliver(paidTransaction());

        verify(f.entityManager).refresh(f.tx, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
    }
}
