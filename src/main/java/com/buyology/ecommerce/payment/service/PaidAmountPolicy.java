package com.buyology.ecommerce.payment.service;

import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.payment.domain.PaymentTransaction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * Whether a settled payment covers what an order is owed.
 *
 * <p>Moved out of OrderService so the classification of an unapplied payment can be tested without
 * its thirty-odd collaborators. It makes two judgement calls.
 *
 * <p><b>The band.</b> Within one currency the amount has to be paid, give or take a cent. A 1% band
 * used to apply everywhere, "for rounding", but rounding is a cent and there is no drift in one
 * currency, so all it bought was a discount: the cart-first flow charges what the client asks, so
 * anyone could pay 99% of a basket and the order went PAID. Across a conversion the band stays, because
 * the rate can move while the customer is on the gateway's page and someone who paid what they were
 * quoted must not be flagged for it. That leaves the same 1% open on a cart-first payment in another
 * currency, until that branch is switched off; an exact check there would flag honest customers.
 *
 * <p><b>No rate available.</b> When the server set the amount from the order, as it does on every
 * order-first payment, a rate would add nothing, and an outage must not stall every paid order in
 * PENDING_PAYMENT. When the client chose the amount, nothing has checked it, so it goes to review.
 */
@Component
public class PaidAmountPolicy {

    private static final Logger log = LoggerFactory.getLogger(PaidAmountPolicy.class);

    private static final BigDecimal ROUNDING = new BigDecimal("0.01");

    /** How far a rate may move between the charge and this check, across a conversion. */
    private static final BigDecimal FX_DRIFT_FLOOR = new BigDecimal("0.99");

    private final com.buyology.ecommerce.currency.service.CurrencyExchangeService currencyExchangeService;

    public PaidAmountPolicy(com.buyology.ecommerce.currency.service.CurrencyExchangeService currencyExchangeService) {
        this.currencyExchangeService = currencyExchangeService;
    }

    public boolean covers(Order order, PaymentTransaction tx) {
        try {
            BigDecimal due = order.getTotalAmount() == null ? BigDecimal.ZERO : order.getTotalAmount();
            if (order.getCreditApplied() != null && order.getCreditApplied().compareTo(BigDecimal.ZERO) > 0) {
                BigDecimal creditInOrderCcy = order.getCreditCurrency() != null
                        && order.getCreditCurrency().equalsIgnoreCase(order.getCurrency())
                        ? order.getCreditApplied()
                        : currencyExchangeService.convert(order.getCreditApplied(),
                                order.getCreditCurrency(), order.getCurrency());
                due = due.subtract(creditInOrderCcy).max(BigDecimal.ZERO);
            }
            boolean sameCurrency = order.getCurrency() != null
                    && order.getCurrency().equalsIgnoreCase(tx.getCurrency());
            BigDecimal paid = tx.getAmount() == null ? BigDecimal.ZERO : tx.getAmount();
            if (sameCurrency) {
                return paid.compareTo(due.subtract(ROUNDING)) >= 0;
            }
            BigDecimal dueInTxCcy = currencyExchangeService.convert(due, order.getCurrency(), tx.getCurrency());
            return paid.compareTo(dueInTxCcy.multiply(FX_DRIFT_FLOOR)) >= 0;
        } catch (Exception e) {
            // An order-first transaction names its order: the server set the amount from it.
            boolean amountSetByServer = tx.getAppOrderId() != null;
            log.error("[PAYMENT] Amount reconciliation failed for order {} / tx {}: {} — {}.",
                    order.getId(), tx.getId(), e.getMessage(),
                    amountSetByServer ? "allowing payment" : "sending it to review");
            return amountSetByServer;
        }
    }
}
