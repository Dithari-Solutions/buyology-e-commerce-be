package com.buyology.ecommerce.distributor.billing;

import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.notification.DistributorCommerceMailer;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier;
import com.buyology.ecommerce.distributor.order.domain.DistributorPaymentMethod;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderLineRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderService;
import com.buyology.ecommerce.distributor.payment.repository.DistributorBankTransferRepository;
import com.buyology.ecommerce.distributor.payment.repository.DistributorPaymentIntentRepository;
import com.buyology.ecommerce.store.repository.CountryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Credit notes: one per source record, applied as invoice payments, and counted once on the statement. */
class DistributorCreditNoteServiceTest {

    private final DistributorCreditNoteRepository notes = mock(DistributorCreditNoteRepository.class);
    private final DistributorInvoiceRepository invoices = mock(DistributorInvoiceRepository.class);
    private final DistributorInvoicePaymentRepository payments = mock(DistributorInvoicePaymentRepository.class);
    private final DistributorOrderService orderService = mock(DistributorOrderService.class);
    private final DocumentNumbers numbers = mock(DocumentNumbers.class);
    private final DistributorInvoiceService invoiceService = new DistributorInvoiceService(invoices, payments,
            mock(DistributorOrderRepository.class), mock(DistributorOrderLineRepository.class),
            mock(DistributorBankTransferRepository.class), numbers, new DistributorProperties(), mock(DistributorAudit.class), notes);
    private final DistributorCreditNoteService service = new DistributorCreditNoteService(notes, invoices, payments,
            invoiceService, orderService, mock(DistributorOrderRepository.class), mock(DistributorBankTransferRepository.class),
            mock(DistributorPaymentIntentRepository.class), mock(DistributorCompanyRepository.class), mock(CountryRepository.class),
            numbers, mock(DistributorNotifier.class), mock(DistributorCommerceMailer.class), mock(DistributorAudit.class));

    private final UUID companyId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        when(notes.save(any(DistributorCreditNote.class))).thenAnswer(call -> {
            DistributorCreditNote n = call.getArgument(0);
            if (n.getId() == null) n.setId(UUID.randomUUID());
            return n;
        });
        when(numbers.next("CN")).thenReturn("CN-261129-0001");
    }

    private DistributorCreditNoteService.Issue issue(String ref, String amount) {
        return new DistributorCreditNoteService.Issue(companyId, DistributorCreditNote.Source.OVERPAYMENT, ref,
                new BigDecimal(amount), "USD", null, null, null, null, null, null, null);
    }

    private DistributorInvoice invoice(String number, String total, int dueInDays) {
        DistributorInvoice invoice = new DistributorInvoice();
        invoice.setId(UUID.randomUUID());
        invoice.setNumber(number);
        invoice.setCompanyId(companyId);
        invoice.setOrderId(UUID.randomUUID());
        invoice.setCurrency("USD");
        invoice.setTotal(new BigDecimal(total));
        invoice.setAmountPaid(BigDecimal.ZERO);
        invoice.setStatus(DistributorInvoice.Status.OPEN);
        invoice.setPaymentMethod(DistributorPaymentMethod.ACCOUNT);
        invoice.setIssuedAt(Instant.now().minus(5, ChronoUnit.DAYS));
        invoice.setDueAt(Instant.now().plus(dueInDays, ChronoUnit.DAYS));
        return invoice;
    }

    @Test
    void oneNotePerSourceRecord() {
        DistributorCreditNote first = service.issue(issue("BT-261129-0005", "120.50"));
        assertThat(first.getAmount()).isEqualByComparingTo("120.50");
        assertThat(first.remaining()).isEqualByComparingTo("120.50");
        when(notes.findBySourceAndSourceRef(DistributorCreditNote.Source.OVERPAYMENT, "BT-261129-0005")).thenReturn(Optional.of(first));

        assertThat(service.issue(issue("BT-261129-0005", "999.00"))).isSameAs(first);
        verify(notes, org.mockito.Mockito.times(1)).save(any());
    }

    @Test
    void applyingPaysTheOldestFirstAsCreditNotePaymentsAndReleasesPaidOrders() {
        DistributorCreditNote note = service.issue(issue("BT-261129-0006", "150.00"));
        DistributorInvoice older = invoice("INV-1", "100.00", 1);
        DistributorInvoice newer = invoice("INV-2", "200.00", 10);

        BigDecimal applied = service.apply(note, List.of(newer, older), Instant.now());

        assertThat(applied).isEqualByComparingTo("150.00");
        assertThat(older.getStatus()).isEqualTo(DistributorInvoice.Status.PAID);
        assertThat(newer.getAmountPaid()).isEqualByComparingTo("50.00");
        assertThat(note.getApplied()).isEqualByComparingTo("150.00");
        assertThat(note.remaining()).isEqualByComparingTo("0");
        ArgumentCaptor<DistributorInvoicePayment> payment = ArgumentCaptor.forClass(DistributorInvoicePayment.class);
        verify(payments, org.mockito.Mockito.times(2)).save(payment.capture());
        assertThat(payment.getAllValues()).allSatisfy(p -> {
            assertThat(p.getMethod()).isEqualTo(DistributorInvoicePayment.Method.CREDIT_NOTE);
            assertThat(p.getCreditNoteId()).isEqualTo(note.getId());
            assertThat(p.getReference()).isEqualTo("CN-261129-0001");
        });
        verify(orderService).releaseAfterPayment(List.of(older), "CN-261129-0001");
    }

    @Test
    void aUsedNoteCannotBeAppliedAgainAndForeignCurrenciesAreSkipped() {
        DistributorCreditNote note = service.issue(issue("pi_123", "50.00"));
        DistributorInvoice aed = invoice("INV-3", "100.00", 1);
        aed.setCurrency("AED");
        when(invoices.findByCompanyIdAndStatus(companyId, DistributorInvoice.Status.OPEN)).thenReturn(List.of(aed));
        assertThatThrownBy(() -> service.applyTo(note, null))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("invoice_not_payable"));
        note.setApplied(new BigDecimal("50.00"));
        assertThatThrownBy(() -> service.applyTo(note, null))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("credit_note_used"));
        verify(payments, never()).save(any());
    }

    @Test
    void theStatementCountsACreditNoteOnceAndNotItsApplications() {
        DistributorInvoice inv = invoice("INV-9", "100.00", 1);
        inv.setIssuedAt(Instant.now().minus(2, ChronoUnit.DAYS));
        inv.setAmountPaid(new BigDecimal("40.00"));
        when(invoices.findByCompanyIdOrderByIssuedAtDesc(companyId)).thenReturn(List.of(inv));
        DistributorInvoicePayment applied = new DistributorInvoicePayment();
        applied.setInvoiceId(inv.getId());
        applied.setPaidAt(Instant.now().minus(1, ChronoUnit.DAYS));
        applied.setAmount(new BigDecimal("40.00"));
        applied.setMethod(DistributorInvoicePayment.Method.CREDIT_NOTE);
        applied.setReference("CN-261129-0001");
        when(payments.findByInvoiceIdInOrderByPaidAtAsc(anyCollection())).thenReturn(List.of(applied));
        DistributorCreditNote note = new DistributorCreditNote();
        note.setNumber("CN-261129-0001");
        note.setSource(DistributorCreditNote.Source.RETURN);
        note.setSourceRef("RMA-261129-0001");
        note.setAmount(new BigDecimal("60.00"));
        note.setApplied(new BigDecimal("40.00"));
        note.setIssuedAt(Instant.now().minus(1, ChronoUnit.DAYS));
        when(notes.findByCompanyIdOrderByIssuedAtDesc(companyId)).thenReturn(List.of(note));

        var statement = invoiceService.statement(companyId, LocalDate.now().minusDays(30), LocalDate.now());

        assertThat(statement.entries()).extracting(e -> e.type()).containsExactly("invoice", "credit_note");
        assertThat(statement.entries().get(1).credit()).isEqualByComparingTo("60.00");
        assertThat(statement.entries().get(1).relatedTo()).isEqualTo("RMA-261129-0001");
        assertThat(statement.closingBalance()).isEqualByComparingTo("40.00");
        assertThat(statement.availableCredit()).isEqualByComparingTo("20.00");
    }
}
