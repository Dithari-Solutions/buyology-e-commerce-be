package com.buyology.ecommerce.distributor.billing;

import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorPaymentMethod;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderLineRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.payment.repository.DistributorBankTransferRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Recording money on invoices: oldest due first, partial, once per source; due dates by payment method. */
class DistributorInvoiceServiceTest {

    private final DistributorInvoiceRepository invoices = mock(DistributorInvoiceRepository.class);
    private final DistributorInvoicePaymentRepository payments = mock(DistributorInvoicePaymentRepository.class);
    private final DocumentNumbers numbers = mock(DocumentNumbers.class);
    private final DistributorInvoiceService service = new DistributorInvoiceService(invoices, payments,
            mock(DistributorOrderRepository.class), mock(DistributorOrderLineRepository.class),
            mock(DistributorBankTransferRepository.class), numbers, new DistributorProperties(), mock(DistributorAudit.class),
            mock(com.buyology.ecommerce.distributor.billing.DistributorCreditNoteRepository.class));

    private static DistributorInvoice invoice(String number, Instant due, String total) {
        DistributorInvoice invoice = new DistributorInvoice();
        invoice.setId(UUID.randomUUID());
        invoice.setCompanyId(UUID.randomUUID());
        invoice.setNumber(number);
        invoice.setIssuedAt(due.minus(Duration.ofDays(7)));
        invoice.setDueAt(due);
        invoice.setTotal(new BigDecimal(total));
        invoice.setAmountPaid(BigDecimal.ZERO);
        invoice.setStatus(DistributorInvoice.Status.OPEN);
        return invoice;
    }

    private static DistributorInvoiceService.PaymentSource transfer(UUID transferId) {
        return new DistributorInvoiceService.PaymentSource(DistributorInvoicePayment.Method.BANK_TRANSFER, "UTR123",
                transferId, null, null, null, Instant.now());
    }

    @Test
    void aPartialTransferPaysTheOldestInvoiceFirst() {
        Instant now = Instant.now();
        DistributorInvoice older = invoice("INV-1", now.minus(Duration.ofDays(3)), "300.00");
        DistributorInvoice newer = invoice("INV-2", now.plus(Duration.ofDays(3)), "500.00");

        DistributorInvoiceService.Recorded recorded = service.record(List.of(newer, older), new BigDecimal("400.00"),
                transfer(UUID.randomUUID()));

        assertThat(older.getStatus()).isEqualTo(DistributorInvoice.Status.PAID);
        assertThat(older.balance()).isEqualByComparingTo("0");
        assertThat(newer.getStatus()).isEqualTo(DistributorInvoice.Status.OPEN);
        assertThat(newer.getAmountPaid()).isEqualByComparingTo("100.00");
        assertThat(newer.balance()).isEqualByComparingTo("400.00");
        assertThat(recorded.paidInFull()).containsExactly(older);
        assertThat(recorded.allocation().unapplied()).isEqualByComparingTo("0");
        ArgumentCaptor<DistributorInvoicePayment> saved = ArgumentCaptor.forClass(DistributorInvoicePayment.class);
        verify(payments, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(DistributorInvoicePayment::getAmount)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("300.00"), new BigDecimal("100.00"));
    }

    @Test
    void theSameTransferNeverPaysAnInvoiceTwice() {
        UUID transferId = UUID.randomUUID();
        DistributorInvoice invoice = invoice("INV-1", Instant.now(), "300.00");
        when(payments.existsByInvoiceIdAndTransferId(invoice.getId(), transferId)).thenReturn(true);

        DistributorInvoiceService.Recorded recorded = service.record(List.of(invoice), new BigDecimal("300.00"), transfer(transferId));

        assertThat(invoice.getAmountPaid()).isEqualByComparingTo("0");
        assertThat(recorded.allocation().unapplied()).isEqualByComparingTo("300.00");
        verify(payments, times(0)).save(any());
    }

    @Test
    void theSameCardPaymentNeverPaysAnInvoiceTwice() {
        DistributorInvoice invoice = invoice("INV-1", Instant.now(), "300.00");
        when(payments.existsByInvoiceIdAndStripePaymentIntentId(eq(invoice.getId()), eq("pi_1"))).thenReturn(true);
        service.record(List.of(invoice), new BigDecimal("300.00"), new DistributorInvoiceService.PaymentSource(
                DistributorInvoicePayment.Method.CARD, "pi_1", null, "pi_1", "visa", "4242", Instant.now()));
        assertThat(invoice.getStatus()).isEqualTo(DistributorInvoice.Status.OPEN);
    }

    @Test
    void dueDatesFollowThePaymentMethod() {
        when(numbers.next(DocumentNumbers.INVOICE)).thenReturn("INV-261129-0001");
        when(invoices.save(any())).thenAnswer(call -> call.getArgument(0));
        DistributorCompany company = new DistributorCompany();
        company.setPaymentTermDays(45);
        Instant now = Instant.parse("2026-11-29T10:00:00Z");

        assertThat(service.issueFor(order(DistributorPaymentMethod.CARD), company, now).getDueAt()).isEqualTo(now);
        assertThat(service.issueFor(order(DistributorPaymentMethod.BANK_TRANSFER), company, now).getDueAt())
                .isEqualTo(now.plus(Duration.ofDays(7)));
        assertThat(service.issueFor(order(DistributorPaymentMethod.ACCOUNT), company, now).getDueAt())
                .isEqualTo(now.plus(Duration.ofDays(45)));
    }

    private static DistributorOrder order(DistributorPaymentMethod method) {
        DistributorOrder order = new DistributorOrder();
        order.setId(UUID.randomUUID());
        order.setCompanyId(UUID.randomUUID());
        order.setNumber("DO-1");
        order.setPaymentMethod(method);
        order.setCurrency("USD");
        order.setSubtotal(new BigDecimal("100.00"));
        order.setShipping(BigDecimal.ZERO);
        order.setVatRate(new BigDecimal("5"));
        order.setVat(new BigDecimal("5.00"));
        order.setTotal(new BigDecimal("105.00"));
        return order;
    }

    @Test
    void creditUsedIsTheOpenOnAccountBalance() {
        DistributorCompany company = new DistributorCompany();
        company.setId(UUID.randomUUID());
        company.setCreditLimit(new BigDecimal("1000.00"));
        Instant now = Instant.now();
        DistributorInvoice onAccount = invoice("INV-1", now.plus(Duration.ofDays(10)), "700.00");
        onAccount.setPaymentMethod(DistributorPaymentMethod.ACCOUNT);
        when(invoices.findByCompanyIdAndStatusAndPaymentMethod(company.getId(), DistributorInvoice.Status.OPEN,
                DistributorPaymentMethod.ACCOUNT)).thenReturn(List.of(onAccount));
        when(invoices.findByCompanyIdAndStatus(company.getId(), DistributorInvoice.Status.OPEN)).thenReturn(List.of(onAccount));

        assertThat(service.accountBlock(company, new BigDecimal("300.00"), now)).isNull();
        assertThat(service.accountBlock(company, new BigDecimal("300.01"), now)).isEqualTo("account_limit");

        onAccount.setDueAt(now.minus(Duration.ofDays(31)));
        assertThat(service.accountBlock(company, new BigDecimal("1.00"), now)).isEqualTo("account_overdue");
    }
}
