package com.buyology.ecommerce.distributor.payment.service;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.billing.DistributorCreditNote;
import com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService;
import com.buyology.ecommerce.distributor.billing.DistributorInvoice;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceService;
import com.buyology.ecommerce.distributor.billing.PaymentAllocator;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.config.DistributorPolicyProperties;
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
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Polling a card payment after Stripe.js confirmed it: the intent is re-read from Stripe (not more than every few
 * seconds) and recorded exactly as the webhook would, and money beyond the invoices becomes account credit.
 */
class DistributorStripeStatusTest {

    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");

    private final StripeClient client = mock(StripeClient.class);
    private final DistributorPaymentIntentRepository intents = mock(DistributorPaymentIntentRepository.class);
    private final DistributorInvoiceRepository invoices = mock(DistributorInvoiceRepository.class);
    private final DistributorInvoiceService invoiceService = mock(DistributorInvoiceService.class);
    private final DistributorCreditNoteService creditNotes = mock(DistributorCreditNoteService.class);
    private final StripeProperties stripe = new StripeProperties();
    private DistributorStripeService service;

    private final UUID companyId = UUID.randomUUID();
    private final DistributorPaymentIntent intent = new DistributorPaymentIntent();
    private final DistributorInvoice invoice = new DistributorInvoice();
    private final DistributorPrincipal payer = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), companyId,
            DistributorMember.Role.FINANCE, "Sara", null);

    private static TransactionTemplate inline() {
        PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        return new TransactionTemplate(manager);
    }

    @BeforeEach
    void setUp() throws Exception {
        stripe.setEnabled(true);
        stripe.setSecretKey("sk_test_0123456789");
        stripe.setWebhookSecret("whsec_unit_test_secret_0123456789");
        service = new DistributorStripeService(stripe, client, intents, mock(DistributorStripeEventRepository.class), invoices,
                invoiceService, mock(DistributorOrderRepository.class), mock(DistributorOrderService.class),
                mock(DistributorCompanyRepository.class), mock(CountryRepository.class), mock(DistributorAudit.class),
                new ObjectMapper(), inline(), Clock.fixed(NOW, ZoneOffset.UTC), creditNotes, new DistributorPolicyProperties());
        intent.setId(UUID.randomUUID());
        intent.setCompanyId(companyId);
        intent.setStripePaymentIntentId("pi_123");
        intent.setAmount(new BigDecimal("1050.00"));
        intent.setAmountMinor(105_000);
        intent.setCurrency("USD");
        intent.setStatus("requires_confirmation");
        intent.setPurpose(DistributorPaymentIntent.Purpose.INVOICES);
        intent.setCreatedByMemberId(payer.memberId());
        invoice.setId(UUID.randomUUID());
        invoice.setNumber("INV-261129-0001");
        intent.setInvoiceIds(new java.util.ArrayList<>(List.of(invoice.getId())));
        when(intents.findByStripePaymentIntentIdAndCompanyId("pi_123", companyId)).thenReturn(Optional.of(intent));
        when(intents.findByStripePaymentIntentId("pi_123")).thenReturn(Optional.of(intent));
        when(intents.findById(intent.getId())).thenReturn(Optional.of(intent));
        when(invoices.findAllById(any())).thenReturn(List.of(invoice));
        when(client.retrievePaymentIntent("pi_123")).thenReturn(new ObjectMapper().readTree(
                "{\"id\":\"pi_123\",\"object\":\"payment_intent\",\"status\":\"succeeded\",\"amount\":105000,"
                        + "\"amount_received\":105000,\"currency\":\"usd\",\"metadata\":{\"dithari_intent_id\":\""
                        + intent.getId() + "\"},\"latest_charge\":{\"payment_method_details\":{\"card\":{\"brand\":\"visa\","
                        + "\"last4\":\"4242\"}}}}"));
    }

    private void recorded(String unapplied) {
        when(invoiceService.record(any(), any(), any())).thenReturn(new DistributorInvoiceService.Recorded(
                new PaymentAllocator.Allocation(List.of(), new BigDecimal(unapplied)), List.of(invoice)));
    }

    @Test
    void aSucceededIntentIsRecordedWhenTheWebhookHasNotArrived() {
        recorded("0.00");
        var status = service.status(payer, "pi_123");

        assertThat(status.recorded()).isTrue();
        assertThat(status.paymentStatus()).isEqualTo("succeeded");
        assertThat(status.invoiceIds()).containsExactly("INV-261129-0001");
        assertThat(intent.getCardLast4()).isEqualTo("4242");
        verify(invoiceService).record(any(), any(), any());
        verify(creditNotes, never()).issue(any());
    }

    @Test
    void pollingDoesNotTurnIntoAStreamOfStripeCalls() {
        when(client.retrievePaymentIntent("pi_123")).thenReturn(new ObjectMapper().createObjectNode()
                .put("id", "pi_123").put("object", "payment_intent").put("status", "processing"));
        service.status(payer, "pi_123");
        var again = service.status(payer, "pi_123");
        verify(client, times(1)).retrievePaymentIntent("pi_123");
        assertThat(again.paymentStatus()).isEqualTo("processing");
        assertThat(again.recorded()).isFalse();
    }

    @Test
    void aRecordedIntentIsNotAskedAgain() {
        intent.setRecordedAt(NOW);
        intent.setStatus("succeeded");
        assertThat(service.status(payer, "pi_123").recorded()).isTrue();
        verify(client, never()).retrievePaymentIntent(any());
    }

    @Test
    void moneyBeyondTheInvoicesBecomesAccountCredit() {
        recorded("50.00");
        DistributorCreditNote note = new DistributorCreditNote();
        when(creditNotes.issue(any())).thenReturn(note);

        service.status(payer, "pi_123");

        ArgumentCaptor<DistributorCreditNoteService.Issue> issue = ArgumentCaptor.forClass(DistributorCreditNoteService.Issue.class);
        verify(creditNotes).issue(issue.capture());
        assertThat(issue.getValue().source()).isEqualTo(DistributorCreditNote.Source.OVERPAYMENT);
        assertThat(issue.getValue().sourceRef()).isEqualTo("pi_123");
        assertThat(issue.getValue().amount()).isEqualByComparingTo("50.00");
        assertThat(issue.getValue().paymentIntentId()).isEqualTo(intent.getId());
    }

    @Test
    void onlyItsCreatorOrPaymentsReadersMayPoll() {
        DistributorPrincipal logistics = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), companyId,
                DistributorMember.Role.LOGISTICS, "Khalid", null);
        assertThatThrownBy(() -> service.status(logistics, "pi_123"))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("forbidden"));
        stripe.setEnabled(false);
        assertThatThrownBy(() -> service.status(payer, "pi_123"))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("card_payments_disabled"));
    }
}
