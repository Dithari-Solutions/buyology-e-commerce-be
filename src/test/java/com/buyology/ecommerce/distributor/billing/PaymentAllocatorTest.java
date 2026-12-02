package com.buyology.ecommerce.distributor.billing;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Money received goes to the oldest due invoice first, capped at each balance; partial payments allowed. */
class PaymentAllocatorTest {

    private static DistributorInvoice invoice(String number, String due, String total, String paid) {
        DistributorInvoice invoice = new DistributorInvoice();
        invoice.setId(UUID.randomUUID());
        invoice.setNumber(number);
        invoice.setIssuedAt(Instant.parse(due).minusSeconds(86_400));
        invoice.setDueAt(Instant.parse(due));
        invoice.setTotal(new BigDecimal(total));
        invoice.setAmountPaid(new BigDecimal(paid));
        invoice.setStatus(DistributorInvoice.Status.OPEN);
        return invoice;
    }

    @Test
    void oldestDueFirstAndPartial() {
        DistributorInvoice newer = invoice("INV-2", "2026-12-20T00:00:00Z", "500.00", "0");
        DistributorInvoice older = invoice("INV-1", "2026-12-01T00:00:00Z", "300.00", "100.00");
        PaymentAllocator.Allocation allocation = PaymentAllocator.allocate(List.of(newer, older), new BigDecimal("450.00"));

        assertThat(allocation.applied().get(0).invoice()).isSameAs(older);
        assertThat(allocation.applied().get(0).amount()).isEqualByComparingTo("200.00");
        assertThat(allocation.applied().get(0).balanceAfter()).isEqualByComparingTo("0.00");
        assertThat(allocation.applied().get(1).invoice()).isSameAs(newer);
        assertThat(allocation.applied().get(1).amount()).isEqualByComparingTo("250.00");
        assertThat(allocation.applied().get(1).balanceAfter()).isEqualByComparingTo("250.00");
        assertThat(allocation.unapplied()).isEqualByComparingTo("0.00");
    }

    @Test
    void moreThanOwedIsUnapplied() {
        DistributorInvoice only = invoice("INV-1", "2026-12-01T00:00:00Z", "300.00", "0");
        PaymentAllocator.Allocation allocation = PaymentAllocator.allocate(List.of(only), new BigDecimal("320.50"));
        assertThat(allocation.total()).isEqualByComparingTo("300.00");
        assertThat(allocation.unapplied()).isEqualByComparingTo("20.50");
    }

    @Test
    void voidAndPaidInvoicesTakeNothing() {
        DistributorInvoice paid = invoice("INV-1", "2026-11-01T00:00:00Z", "100.00", "100.00");
        DistributorInvoice voided = invoice("INV-2", "2026-11-02T00:00:00Z", "100.00", "0");
        voided.setStatus(DistributorInvoice.Status.VOID);
        DistributorInvoice open = invoice("INV-3", "2026-11-03T00:00:00Z", "100.00", "0");
        PaymentAllocator.Allocation allocation = PaymentAllocator.allocate(List.of(open, voided, paid), new BigDecimal("50"));
        assertThat(allocation.applied()).extracting(PaymentAllocator.Applied::amount)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal("50"));
    }

    @Test
    void sameDueDateFallsBackToIssueThenNumber() {
        DistributorInvoice b = invoice("INV-B", "2026-12-01T00:00:00Z", "100.00", "0");
        DistributorInvoice a = invoice("INV-A", "2026-12-01T00:00:00Z", "100.00", "0");
        PaymentAllocator.Allocation allocation = PaymentAllocator.allocate(List.of(b, a), new BigDecimal("100"));
        assertThat(allocation.applied().get(0).invoice().getNumber()).isEqualTo("INV-A");
        assertThat(allocation.applied().get(0).amount()).isEqualByComparingTo("100");
        assertThat(allocation.applied().get(1).amount()).isEqualByComparingTo("0");
    }
}
