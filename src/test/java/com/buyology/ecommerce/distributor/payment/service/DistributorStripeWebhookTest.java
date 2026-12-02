package com.buyology.ecommerce.distributor.payment.service;

import com.buyology.ecommerce.distributor.billing.DistributorInvoice;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceService;
import com.buyology.ecommerce.distributor.billing.PaymentAllocator;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.config.StripeProperties;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderService;
import com.buyology.ecommerce.distributor.payment.domain.DistributorPaymentIntent;
import com.buyology.ecommerce.distributor.payment.repository.DistributorPaymentIntentRepository;
import com.buyology.ecommerce.distributor.payment.repository.DistributorStripeEventRepository;
import com.buyology.ecommerce.store.repository.CountryRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The Stripe webhook: only a correctly signed, fresh delivery is processed, each event once, and only for
 * the amount the intent was created for. Good, bad, stale and replayed deliveries.
 */
class DistributorStripeWebhookTest {

    private static final String SECRET = "whsec_unit_test_secret_0123456789";
    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");

    private final StripeClient client = mock(StripeClient.class);
    private final DistributorPaymentIntentRepository intents = mock(DistributorPaymentIntentRepository.class);
    private final DistributorStripeEventRepository events = mock(DistributorStripeEventRepository.class);
    private final DistributorInvoiceRepository invoices = mock(DistributorInvoiceRepository.class);
    private final DistributorInvoiceService invoiceService = mock(DistributorInvoiceService.class);
    private final DistributorOrderService orderService = mock(DistributorOrderService.class);
    private final StripeProperties stripe = new StripeProperties();
    private DistributorStripeService service;
    private final com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService creditNotes =
            mock(com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService.class);

    private final DistributorPaymentIntent intent = new DistributorPaymentIntent();
    private final DistributorInvoice invoice = new DistributorInvoice();

    /** Runs the callback with no real transaction, as the tests need no database. */
    private static TransactionTemplate inline() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        return new TransactionTemplate(manager);
    }

    @BeforeEach
    void setUp() {
        stripe.setEnabled(true);
        stripe.setSecretKey("sk_test_0123456789");
        stripe.setWebhookSecret(SECRET);
        service = new DistributorStripeService(stripe, client, intents, events, invoices, invoiceService,
                mock(DistributorOrderRepository.class), orderService, mock(DistributorCompanyRepository.class),
                mock(CountryRepository.class), mock(DistributorAudit.class), new ObjectMapper(), inline(),
                Clock.fixed(NOW, ZoneOffset.UTC), creditNotes, new com.buyology.ecommerce.distributor.config.DistributorPolicyProperties());

        intent.setId(UUID.randomUUID());
        intent.setCompanyId(UUID.randomUUID());
        intent.setStripePaymentIntentId("pi_123");
        intent.setAmount(new BigDecimal("1050.00"));
        intent.setAmountMinor(105_000);
        intent.setCurrency("USD");
        intent.setStatus("requires_payment_method");
        invoice.setId(UUID.randomUUID());
        intent.setInvoiceIds(new java.util.ArrayList<>(List.of(invoice.getId())));
        when(intents.findByStripePaymentIntentId("pi_123")).thenReturn(Optional.of(intent));
        when(invoices.findAllById(any())).thenReturn(List.of(invoice));
        when(invoiceService.record(any(), any(), any())).thenReturn(new DistributorInvoiceService.Recorded(
                new PaymentAllocator.Allocation(List.of(), new BigDecimal("0.00")), List.of(invoice)));
        when(events.claim(any(), anyString(), anyString(), any(), any())).thenReturn(1);
        when(client.retrievePaymentIntent("pi_123")).thenReturn(new ObjectMapper().createObjectNode());
    }

    private String succeeded(String eventId, long amountReceived, String metadataIntentId) {
        return "{\"id\":\"" + eventId + "\",\"type\":\"payment_intent.succeeded\",\"data\":{\"object\":{"
                + "\"id\":\"pi_123\",\"object\":\"payment_intent\",\"amount\":" + amountReceived + ",\"amount_received\":"
                + amountReceived + ",\"currency\":\"usd\",\"status\":\"succeeded\",\"metadata\":{\"dithari_intent_id\":\""
                + metadataIntentId + "\"}}}}";
    }

    private DistributorStripeService.WebhookOutcome deliver(String body, long signedAt, String secret) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return service.handleWebhook(bytes, StripeSignatureVerifier.header(bytes, secret, signedAt));
    }

    @Test
    void aGoodDeliveryRecordsThePaymentAndReleasesTheOrder() {
        DistributorStripeService.WebhookOutcome outcome = deliver(succeeded("evt_1", 105_000, intent.getId().toString()),
                NOW.getEpochSecond() - 5, SECRET);

        assertThat(outcome.status()).isEqualTo(HttpStatus.OK);
        assertThat(outcome.outcome()).isEqualTo("recorded");
        verify(invoiceService).record(eq(List.of(invoice)), eq(new BigDecimal("1050.00")), any());
        verify(orderService).releaseAfterPayment(List.of(invoice), "pi_123");
        assertThat(intent.getStatus()).isEqualTo("succeeded");
        assertThat(intent.getRecordedAt()).isEqualTo(NOW);
    }

    @Test
    void aBadSignatureChangesNothing() {
        DistributorStripeService.WebhookOutcome outcome = deliver(succeeded("evt_1", 105_000, intent.getId().toString()),
                NOW.getEpochSecond(), "whsec_attacker");
        assertThat(outcome.status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(outcome.outcome()).isEqualTo("bad_signature");
        verify(events, never()).claim(any(), anyString(), anyString(), any(), any());
        verify(invoiceService, never()).record(any(), any(), any());
    }

    @Test
    void aStaleDeliveryIsRefused() {
        DistributorStripeService.WebhookOutcome outcome = deliver(succeeded("evt_1", 105_000, intent.getId().toString()),
                NOW.getEpochSecond() - 600, SECRET);
        assertThat(outcome.status()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(outcome.outcome()).isEqualTo("stale");
        verify(invoiceService, never()).record(any(), any(), any());
    }

    @Test
    void aReplayedEventIsAcknowledgedButNotProcessedAgain() {
        when(events.claim(any(), eq("evt_1"), anyString(), any(), any())).thenReturn(1, 0);
        String body = succeeded("evt_1", 105_000, intent.getId().toString());
        assertThat(deliver(body, NOW.getEpochSecond(), SECRET).outcome()).isEqualTo("recorded");
        DistributorStripeService.WebhookOutcome replay = deliver(body, NOW.getEpochSecond(), SECRET);
        assertThat(replay.status()).isEqualTo(HttpStatus.OK);
        assertThat(replay.outcome()).isEqualTo("duplicate");
        verify(invoiceService, times(1)).record(any(), any(), any());
    }

    @Test
    void aSecondEventForAnAlreadyRecordedIntentIsNotRecordedAgain() {
        assertThat(deliver(succeeded("evt_1", 105_000, intent.getId().toString()), NOW.getEpochSecond(), SECRET).outcome())
                .isEqualTo("recorded");
        assertThat(deliver(succeeded("evt_2", 105_000, intent.getId().toString()), NOW.getEpochSecond(), SECRET).outcome())
                .isEqualTo("already_recorded");
        verify(invoiceService, times(1)).record(any(), any(), any());
    }

    @Test
    void anAmountOrMetadataMismatchIsNotRecorded() {
        assertThat(deliver(succeeded("evt_1", 100, intent.getId().toString()), NOW.getEpochSecond(), SECRET).outcome())
                .isEqualTo("amount_mismatch");
        assertThat(deliver(succeeded("evt_2", 105_000, UUID.randomUUID().toString()), NOW.getEpochSecond(), SECRET).outcome())
                .isEqualTo("metadata_mismatch");
        verify(invoiceService, never()).record(any(), any(), any());
    }

    @Test
    void whenStripeIsOffTheWebhookSaysSo() {
        stripe.setEnabled(false);
        assertThat(deliver(succeeded("evt_1", 105_000, intent.getId().toString()), NOW.getEpochSecond(), SECRET).status())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void aFailedPaymentIsRecordedAsAFailure() {
        String body = "{\"id\":\"evt_9\",\"type\":\"payment_intent.payment_failed\",\"data\":{\"object\":{\"id\":\"pi_123\","
                + "\"object\":\"payment_intent\",\"last_payment_error\":{\"code\":\"card_declined\",\"decline_code\":\"insufficient_funds\"}}}}";
        assertThat(deliver(body, NOW.getEpochSecond(), SECRET).outcome()).isEqualTo("updated");
        assertThat(intent.getFailureCode()).isEqualTo("insufficient_funds");
        assertThat(intent.getStatus()).isEqualTo("requires_payment_method");
    }
}
