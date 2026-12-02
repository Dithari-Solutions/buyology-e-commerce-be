package com.buyology.ecommerce.payment.service;

import com.buyology.ecommerce.membership.domain.CreditPaybackAttempt;
import com.buyology.ecommerce.membership.repository.CreditPaybackAttemptRepository;
import com.buyology.ecommerce.membership.service.CreditPaybackService;
import com.buyology.ecommerce.payment.domain.PaymentMethodConfig;
import com.buyology.ecommerce.payment.enums.PaymentMethodType;
import com.buyology.ecommerce.payment.enums.PaymentStatus;
import com.buyology.ecommerce.payment.exception.PaymentGatewayException;
import com.buyology.ecommerce.payment.repository.PaymentMethodConfigRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.buyology.ecommerce.payment.service.PaymobCallbackFixture.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * A signed callback must only ever repay the debt it paid for, and only by what it paid.
 *
 * <p>The webhook used to pick the credit route from {@code merchant_order_id}, which Paymob's HMAC
 * does not sign, and that route skipped every binding check. The HMAC also joins its fields with no
 * separator, so digits can move between neighbours under the same signature: "5000" + "2026-11-03..."
 * reads as "50002026" + "-11-03...". An approved member could pay 50.00 AED, rewrite the callback to
 * 500,020.26 AED, close the debt and top up their wallet.
 */
class CreditPaybackCallbackTest {

    private static final long PAYBACK_ORDER = 555666777L;
    private static final long PAYBACK_CENTS = 5000L;
    private static final UUID USAGE = UUID.fromString("7d0f0000-0000-4000-8000-00000000abcd");
    private static final String REFERENCE = "CRED-" + USAGE + "-1789000000000";
    private static final String CARD_INTEGRATION = "5133859";

    private final PaymobCallbackFixture f = new PaymobCallbackFixture();
    private final CreditPaybackService payback = mock(CreditPaybackService.class);
    private final CreditPaybackAttemptRepository attempts = f.first(CreditPaybackAttemptRepository.class);
    private final CreditPaybackAttempt attempt =
            new CreditPaybackAttempt(USAGE, PAYBACK_ORDER, REFERENCE, PAYBACK_CENTS, "AED");

    @BeforeEach
    void setUp() {
        @SuppressWarnings("unchecked")
        ObjectProvider<CreditPaybackService> provider = (ObjectProvider<CreditPaybackService>)
                ReflectionTestUtils.getField(f.service, "creditPaybackProvider");
        when(provider.getObject()).thenReturn(payback);
        when(payback.markPaid(any(), any())).thenReturn(new BigDecimal("50.00"));
        when(attempts.findByPaymobOrderId(PAYBACK_ORDER)).thenReturn(Optional.of(attempt));

        PaymentMethodConfig card = new PaymentMethodConfig();
        card.setProvider(f.provider);
        card.setIntegrationId(CARD_INTEGRATION);
        when(f.first(PaymentMethodConfigRepository.class)
                .findByProviderAndMethodTypeAndIsActiveTrue(f.provider, PaymentMethodType.CARD))
                .thenReturn(Optional.of(card));
    }

    /** The member's genuine payback, as Paymob holds it and as Paymob signs it. */
    private static ObjectNode genuine() {
        ObjectNode obj = paidTransaction().put("amount_cents", PAYBACK_CENTS);
        obj.putObject("order").put("id", PAYBACK_ORDER).put("merchant_order_id", REFERENCE);
        return obj;
    }

    private void assertNothingCredited() {
        verify(payback, never()).markPaid(any(), any());
        assertNull(attempt.getSettledAt());
    }

    // ── The honest member ────────────────────────────────────────────────────

    @Test
    void aGenuinePaybackCreditsExactlyWhatWasPaid() {
        f.paymobAnswers(genuine());

        assertTrue(f.deliver(genuine()));

        verify(payback).markPaid(REFERENCE, new BigDecimal("50.00"));
        assertNotNull(attempt.getSettledAt());
        verify(f.ledger).claim(any(), eq(PAYMOB_TXN + ":success"), any());
    }

    @Test
    void theBrowserRedirectCanConfirmAPaybackToo() {
        // The redirect carries every field as a string and no merchant reference at all.
        JsonNode obj = genuine();
        String payload = f.service.buildRedirectWebhookPayload(Map.ofEntries(
                Map.entry("hmac", f.signed(obj).hmac()),
                Map.entry("id", String.valueOf(PAYMOB_TXN)), Map.entry("amount_cents", String.valueOf(PAYBACK_CENTS)),
                Map.entry("created_at", obj.get("created_at").asText()), Map.entry("currency", "AED"),
                Map.entry("error_occured", "false"), Map.entry("has_parent_transaction", "false"),
                Map.entry("integration_id", CARD_INTEGRATION), Map.entry("is_3d_secure", "true"),
                Map.entry("is_auth", "false"), Map.entry("is_capture", "false"), Map.entry("is_refunded", "false"),
                Map.entry("is_standalone_payment", "true"), Map.entry("is_voided", "false"),
                Map.entry("order", String.valueOf(PAYBACK_ORDER)), Map.entry("owner", "1854248"),
                Map.entry("pending", "false"), Map.entry("source_data.pan", "2346"),
                Map.entry("source_data.sub_type", "MasterCard"), Map.entry("source_data.type", "card"),
                Map.entry("success", "true")));
        f.paymobAnswers(genuine());

        assertTrue(f.service.handleWebhook(payload, f.signed(obj).hmac()));

        verify(payback).markPaid(REFERENCE, new BigDecimal("50.00"));
    }

    @Test
    void aDeclinedPaybackIsRecordedAndCreditsNothing() {
        assertTrue(f.deliver(genuine().put("success", false)));

        assertNothingCredited();
        verify(f.ledger).claim(any(), eq(PAYMOB_TXN + ":failed"), any());
    }

    @Test
    void aPaybackOpenedBeforeThisDeployStillCredits() {
        // In flight across the deploy: no attempt row, so Paymob's own record has to prove it.
        when(attempts.findByPaymobOrderId(PAYBACK_ORDER)).thenReturn(Optional.empty());
        f.paymobAnswers(genuine());

        assertTrue(f.deliver(genuine()));

        verify(payback).markPaid(REFERENCE, new BigDecimal("50.00"));
    }

    @Test
    void aReplayOfAPaybackFromBeforeTheLedgerKeyHadItsOutcomeIsNotCreditedAgain() {
        // Those events are held under the bare transaction id, so the claim would not collide with
        // them, and Paymob's record of an old payment still reads as paid.
        when(attempts.findByPaymobOrderId(PAYBACK_ORDER)).thenReturn(Optional.empty());
        when(f.ledger.existsByEventKey(String.valueOf(PAYMOB_TXN))).thenReturn(true);
        f.paymobAnswers(genuine());

        assertTrue(f.deliver(genuine()));

        assertNothingCredited();
    }

    // ── The attack ───────────────────────────────────────────────────────────

    @Test
    void digitsMovedAcrossTheSignatureCreditNothing() {
        // The exact rewrite: "5000" + "2026-11-03T..." becomes "50002026" + "-11-03T...".
        ObjectNode rewritten = genuine().put("amount_cents", 50002026L).put("created_at", "-11-03T10:47:27.721414");
        assertEquals(PaymobHmacValidator.buildConcatString(genuine()),
                PaymobHmacValidator.buildConcatString(rewritten), "the same signature covers both");
        f.paymobAnswers(genuine());

        f.deliver(rewritten);

        assertNothingCredited();
    }

    @Test
    void aRewrittenAmountCreditsNothingEvenWithAWellFormedDate() {
        f.paymobAnswers(genuine());

        f.deliver(genuine().put("amount_cents", 50002026L));

        assertNothingCredited();
    }

    @Test
    void anAmountOtherThanTheCheckoutsCreditsNothing() {
        // Both sides agree, and it is still not what this checkout charged.
        ObjectNode other = genuine().put("amount_cents", 7000L);
        f.paymobAnswers(other);

        f.deliver(other);

        assertNothingCredited();
    }

    @Test
    void aPaidOrderCallbackCannotBeRepointedAtADebt() {
        // A genuine signed order payment, with only the unsigned reference edited.
        ObjectNode forged = paidTransaction();
        forged.with("order").put("merchant_order_id", REFERENCE);
        f.paymobAnswers(paidTransaction());

        f.deliver(forged);

        assertNothingCredited();
        assertEquals(PaymentStatus.SUCCESS, f.tx.getStatus(), "it stays the order payment it really was");
    }

    @Test
    void aForeignSignedCallbackClaimingACreditReferenceCreditsNothing() {
        // Signed, under an order we have no record of, and Paymob's record names something else.
        ObjectNode forged = paidTransaction();
        forged.putObject("order").put("id", 123L).put("merchant_order_id", REFERENCE);
        ObjectNode actual = paidTransaction();
        actual.putObject("order").put("id", 123L).put("merchant_order_id", "another-platform-reference");
        f.paymobAnswers(actual);

        assertTrue(f.deliver(forged));

        assertNothingCredited();
        assertTrue(f.storedEvents().get(0).getError().contains("manual"), f.storedEvents().get(0).getError());
    }

    @Test
    void aSignatureAloneCannotCredit() {
        f.paymobAnswers(genuine().put("success", false));

        f.deliver(genuine());

        assertNothingCredited();
    }

    @Test
    void aReversedPaymentCannotCredit() {
        f.paymobAnswers(genuine().put("is_refunded", true));

        f.deliver(genuine());

        assertNothingCredited();
    }

    @Test
    void anAttemptIsCreditedOnlyOnce() {
        attempt.setSettledAt(java.time.Instant.now());
        f.paymobAnswers(genuine().put("id", PAYMOB_TXN + 1));

        f.deliver(genuine().put("id", PAYMOB_TXN + 1));

        verify(payback, never()).markPaid(any(), any());
    }

    // ── Strict fields ────────────────────────────────────────────────────────

    @Test
    void aCallbackFromAnotherIntegrationCreditsNothing() {
        f.paymobAnswers(genuine());

        f.deliver(genuine().put("integration_id", 999));

        assertNothingCredited();
    }

    @Test
    void aConfiguredOwnerMustMatch() {
        when(f.properties.getOwnerId()).thenReturn("1");
        f.paymobAnswers(genuine());

        f.deliver(genuine());

        assertNothingCredited();
    }

    @Test
    void aMatchingOwnerPasses() {
        when(f.properties.getOwnerId()).thenReturn("1854248");
        f.paymobAnswers(genuine());

        f.deliver(genuine());

        verify(payback).markPaid(any(), any());
    }

    // ── When Paymob cannot be asked ──────────────────────────────────────────

    @Test
    void anUnreachableGatewayCreditsNothingAndAsksForTheCallbackAgain() {
        when(f.paymob.getTransaction(any(), any(), any(), any()))
                .thenThrow(new PaymentGatewayException("timed out", null));

        assertFalse(f.deliver(genuine()), "no sweep covers paybacks, so a redelivery is all there is");

        assertNothingCredited();
        verify(f.ledger, never()).claim(any(), any(), any());
        assertFalse(f.storedEvents().get(0).isProcessed());
    }

    @Test
    void aDuplicateCreditsNothing() {
        when(f.ledger.claim(any(), any(), any())).thenReturn(0);
        f.paymobAnswers(genuine());

        assertTrue(f.deliver(genuine()));

        assertNothingCredited();
    }

    @Test
    void anUncreditablePaymentLeavesARowForAHuman() {
        // Paid at Paymob, but the debt had been reversed: the money needs someone to look at it.
        when(payback.markPaid(any(), any())).thenReturn(BigDecimal.ZERO);
        f.paymobAnswers(genuine());

        f.deliver(genuine());

        assertFalse(f.storedEvents().get(0).isProcessed());
    }
}
