package com.buyology.ecommerce.distributor.payment;

import com.buyology.ecommerce.distributor.billing.DistributorInvoice;
import com.buyology.ecommerce.distributor.billing.DistributorInvoicePaymentRepository;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceService;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DistributorMailer;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderLineRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderService;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.BankTransferInput;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.ProofRef;
import com.buyology.ecommerce.distributor.payment.domain.DistributorBankTransfer;
import com.buyology.ecommerce.distributor.payment.domain.DistributorBankTransferAllocation;
import com.buyology.ecommerce.distributor.payment.repository.DistributorBankTransferAllocationRepository;
import com.buyology.ecommerce.distributor.payment.repository.DistributorBankTransferEventRepository;
import com.buyology.ecommerce.distributor.payment.repository.DistributorBankTransferRepository;
import com.buyology.ecommerce.distributor.payment.repository.DistributorFileRepository;
import com.buyology.ecommerce.distributor.payment.service.DistributorBankTransferService;
import com.buyology.ecommerce.distributor.payment.service.DistributorFileService;
import com.buyology.ecommerce.store.repository.CountryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Dithari's review of a bank transfer: the amount received is applied to the transfer's invoices oldest
 * due first, partial payments allowed, paid-off invoices release their orders, the rest is unapplied.
 */
class DistributorBankTransferServiceTest {

    private final DistributorBankTransferRepository transfers = mock(DistributorBankTransferRepository.class);
    private final DistributorBankTransferAllocationRepository allocations = mock(DistributorBankTransferAllocationRepository.class);
    private final DistributorInvoiceRepository invoices = mock(DistributorInvoiceRepository.class);
    private final DistributorInvoicePaymentRepository payments = mock(DistributorInvoicePaymentRepository.class);
    private final DistributorOrderService orderService = mock(DistributorOrderService.class);
    private final DocumentNumbers numbers = mock(DocumentNumbers.class);
    private final com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService creditNotes =
            mock(com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService.class);
    private final com.buyology.ecommerce.distributor.config.DistributorPolicyProperties policy =
            new com.buyology.ecommerce.distributor.config.DistributorPolicyProperties();
    private final DistributorInvoiceService invoiceService = new DistributorInvoiceService(invoices, payments,
            mock(DistributorOrderRepository.class), mock(DistributorOrderLineRepository.class), transfers, numbers,
            new DistributorProperties(), mock(DistributorAudit.class),
            mock(com.buyology.ecommerce.distributor.billing.DistributorCreditNoteRepository.class));
    private final DistributorBankTransferService service = new DistributorBankTransferService(transfers, allocations,
            mock(DistributorBankTransferEventRepository.class), mock(DistributorFileRepository.class), mock(DistributorFileService.class),
            invoices, invoiceService, mock(DistributorOrderRepository.class), orderService, mock(DistributorCompanyRepository.class),
            mock(CountryRepository.class), numbers, mock(DistributorMailer.class), mock(DistributorAudit.class), new DistributorProperties(),
            mock(com.buyology.ecommerce.distributor.notification.DistributorNotifier.class), creditNotes, policy);

    private final DistributorBankTransfer transfer = new DistributorBankTransfer();
    private DistributorInvoice older;
    private DistributorInvoice newer;

    private static DistributorInvoice invoice(String number, Instant due, String total) {
        DistributorInvoice invoice = new DistributorInvoice();
        invoice.setId(UUID.randomUUID());
        invoice.setNumber(number);
        invoice.setIssuedAt(due.minus(Duration.ofDays(7)));
        invoice.setDueAt(due);
        invoice.setTotal(new BigDecimal(total));
        invoice.setAmountPaid(BigDecimal.ZERO);
        invoice.setStatus(DistributorInvoice.Status.OPEN);
        invoice.setOrderId(UUID.randomUUID());
        return invoice;
    }

    @BeforeEach
    void setUp() {
        Instant now = Instant.now();
        older = invoice("INV-1", now.minus(Duration.ofDays(2)), "1000.00");
        newer = invoice("INV-2", now.plus(Duration.ofDays(5)), "600.00");
        transfer.setId(UUID.randomUUID());
        transfer.setNumber("BT-261129-0001");
        transfer.setCompanyId(UUID.randomUUID());
        transfer.setStatus(DistributorBankTransfer.Status.UNDER_REVIEW);
        transfer.setBankReference("UTR-778899");
        transfer.setCurrency("USD");
        transfer.setTransferDate(java.time.LocalDate.now());
        when(transfers.findByNumber(transfer.getNumber())).thenReturn(Optional.of(transfer));
        when(allocations.findByTransferId(transfer.getId())).thenReturn(List.of(
                new DistributorBankTransferAllocation(transfer.getId(), newer.getId(), newer.balance()),
                new DistributorBankTransferAllocation(transfer.getId(), older.getId(), older.balance())));
        when(invoices.findAllById(anyCollection())).thenReturn(List.of(newer, older));
        when(numbers.next(DocumentNumbers.RECEIPT)).thenReturn("RCPT-261129-0002");
        when(transfers.findByIdIn(any())).thenReturn(List.of());
    }

    @Test
    void aPartialPaymentClearsTheOldestInvoiceAndReleasesOnlyItsOrder() {
        service.approve(transfer.getNumber(), new BigDecimal("1250.00"), UUID.randomUUID());

        assertThat(older.getStatus()).isEqualTo(DistributorInvoice.Status.PAID);
        assertThat(newer.getAmountPaid()).isEqualByComparingTo("250.00");
        assertThat(newer.getStatus()).isEqualTo(DistributorInvoice.Status.OPEN);
        assertThat(transfer.getStatus()).isEqualTo(DistributorBankTransfer.Status.APPROVED);
        assertThat(transfer.getAmountReceived()).isEqualByComparingTo("1250.00");
        assertThat(transfer.getUnapplied()).isEqualByComparingTo("0");
        assertThat(transfer.getReceiptNumber()).isEqualTo("RCPT-261129-0002");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<DistributorInvoice>> released = ArgumentCaptor.forClass(Collection.class);
        verify(orderService).releaseAfterPayment(released.capture(), anyString());
        assertThat(released.getValue()).containsExactly(older);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<DistributorBankTransferAllocation>> rows = ArgumentCaptor.forClass(List.class);
        verify(allocations).saveAll(rows.capture());
        DistributorBankTransferAllocation forNewer = rows.getValue().stream()
                .filter(r -> r.getInvoiceId().equals(newer.getId())).findFirst().orElseThrow();
        assertThat(forNewer.getApplied()).isEqualByComparingTo("250.00");
        assertThat(forNewer.getBalanceAfter()).isEqualByComparingTo("350.00");
    }

    @Test
    void anOverpaymentIsReportedAsUnapplied() {
        service.approve(transfer.getNumber(), new BigDecimal("1700.00"), UUID.randomUUID());
        assertThat(transfer.getUnapplied()).isEqualByComparingTo("100.00");
        assertThat(older.getStatus()).isEqualTo(DistributorInvoice.Status.PAID);
        assertThat(newer.getStatus()).isEqualTo(DistributorInvoice.Status.PAID);
    }

    @Test
    void aDecidedTransferIsNotDecidedAgain() {
        transfer.setStatus(DistributorBankTransfer.Status.APPROVED);
        assertThatThrownBy(() -> service.approve(transfer.getNumber(), new BigDecimal("1"), UUID.randomUUID()))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("not_open"));
        transfer.setStatus(DistributorBankTransfer.Status.WITHDRAWN);
        assertThatThrownBy(() -> service.reject(transfer.getNumber(), "other", "x", UUID.randomUUID()))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("not_open"));
        verify(orderService, never()).releaseAfterPayment(any(), any());
    }

    @Test
    void theAmountMustBePositiveWithCents() {
        assertThatThrownBy(() -> service.approve(transfer.getNumber(), new BigDecimal("0"), UUID.randomUUID()))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("invalid_amount"));
        assertThatThrownBy(() -> service.approve(transfer.getNumber(), new BigDecimal("10.001"), UUID.randomUUID()))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("invalid_amount"));
    }

    @Test
    void rejectingNeedsAReasonAndANoteForOther() {
        assertThatThrownBy(() -> service.reject(transfer.getNumber(), "because", null, UUID.randomUUID()))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("reason_required"));
        assertThatThrownBy(() -> service.reject(transfer.getNumber(), "other", " ", UUID.randomUUID()))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("reason_required"));
        service.reject(transfer.getNumber(), "amount_mismatch", null, UUID.randomUUID());
        assertThat(transfer.getStatus()).isEqualTo(DistributorBankTransfer.Status.REJECTED);
        assertThat(transfer.getRejectionReason()).isEqualTo(DistributorBankTransfer.RejectionReason.AMOUNT_MISMATCH);
    }

    @Test
    void submissionValidationUsesTheDashboardsCodes() {
        java.time.LocalDate today = java.time.LocalDate.parse("2026-11-29");
        List<ProofRef> proof = List.of(new ProofRef(UUID.randomUUID()));
        assertCode(new BankTransferInput(List.of(), new BigDecimal("10"), "2026-11-28", "Bank", "Holder", "UTR1234", proof, null, null),
                today, "transfer_invoices_required");
        assertCode(new BankTransferInput(List.of("INV-1"), null, "2026-11-28", "Bank", "Holder", "UTR1234", proof, null, null),
                today, "transfer_amount_required");
        assertCode(new BankTransferInput(List.of("INV-1"), new BigDecimal("10.555"), "2026-11-28", "Bank", "Holder", "UTR1234", proof, null, null),
                today, "transfer_amount_invalid");
        assertCode(new BankTransferInput(List.of("INV-1"), new BigDecimal("10000000.01"), "2026-11-28", "Bank", "Holder", "UTR1234", proof, null, null),
                today, "transfer_amount_too_large");
        assertCode(new BankTransferInput(List.of("INV-1"), new BigDecimal("10"), "2026-11-30", "Bank", "Holder", "UTR1234", proof, null, null),
                today, "transfer_date_future");
        assertCode(new BankTransferInput(List.of("INV-1"), new BigDecimal("10"), "2025-11-28", "Bank", "Holder", "UTR1234", proof, null, null),
                today, "transfer_date_too_old");
        assertCode(new BankTransferInput(List.of("INV-1"), new BigDecimal("10"), "2026-11-28", "B", "Holder", "UTR1234", proof, null, null),
                today, "transfer_bank_required");
        assertCode(new BankTransferInput(List.of("INV-1"), new BigDecimal("10"), "2026-11-28", "Bank", "Holder", "#bad", proof, null, null),
                today, "transfer_reference_format");
        assertCode(new BankTransferInput(List.of("INV-1"), new BigDecimal("10"), "2026-11-28", "Bank", "Holder", "UTR1234", List.of(), null, null),
                today, "transfer_proof_required");
        assertCode(new BankTransferInput(List.of("INV-1"), new BigDecimal("10"), "2026-11-28", "Bank", "Holder", "UTR1234",
                List.of(new ProofRef(UUID.randomUUID()), new ProofRef(UUID.randomUUID()), new ProofRef(UUID.randomUUID()),
                        new ProofRef(UUID.randomUUID())), null, null), today, "transfer_proof_too_many");
    }

    private static void assertCode(BankTransferInput input, java.time.LocalDate today, String code) {
        assertThatThrownBy(() -> invokeValidate(input, today))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }

    /** The validator is package-private; reach it the way a same-package test would. */
    private static void invokeValidate(BankTransferInput input, java.time.LocalDate today) throws Throwable {
        var method = DistributorBankTransferService.class.getDeclaredMethod("validate", BankTransferInput.class, java.time.LocalDate.class);
        method.setAccessible(true);
        try {
            method.invoke(null, input, today);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
