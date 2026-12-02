package com.buyology.ecommerce.distributor.billing;

import com.buyology.ecommerce.distributor.common.Money;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * How money received is spread over invoices: oldest due date first (then oldest issued), each capped at
 * its balance, so a partial payment clears the oldest debt before touching newer invoices. What is left
 * over is unapplied (an over-payment held on the account). Pure arithmetic; the caller records it.
 */
public final class PaymentAllocator {

    public record Applied(DistributorInvoice invoice, BigDecimal amount, BigDecimal balanceAfter) {}

    public record Allocation(List<Applied> applied, BigDecimal unapplied) {
        public BigDecimal total() {
            return applied.stream().map(Applied::amount).reduce(Money.ZERO, BigDecimal::add);
        }
    }

    public static final Comparator<DistributorInvoice> OLDEST_FIRST = Comparator
            .comparing(DistributorInvoice::getDueAt)
            .thenComparing(DistributorInvoice::getIssuedAt)
            .thenComparing(DistributorInvoice::getNumber);

    private PaymentAllocator() {
    }

    public static Allocation allocate(List<DistributorInvoice> invoices, BigDecimal amount) {
        BigDecimal remaining = Money.of(amount);
        List<DistributorInvoice> ordered = new ArrayList<>(invoices);
        ordered.sort(OLDEST_FIRST);
        List<Applied> applied = new ArrayList<>();
        for (DistributorInvoice invoice : ordered) {
            BigDecimal balance = invoice.balance();
            if (invoice.getStatus() == DistributorInvoice.Status.VOID || balance.signum() <= 0 || remaining.signum() <= 0) {
                applied.add(new Applied(invoice, Money.ZERO, balance));
                continue;
            }
            BigDecimal amountHere = Money.min(remaining, balance);
            remaining = remaining.subtract(amountHere);
            applied.add(new Applied(invoice, amountHere, balance.subtract(amountHere)));
        }
        return new Allocation(applied, Money.max(Money.ZERO, remaining));
    }
}
