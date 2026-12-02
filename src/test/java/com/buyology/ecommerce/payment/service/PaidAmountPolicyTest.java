package com.buyology.ecommerce.payment.service;

import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.payment.domain.PaymentTransaction;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Pins what counts as having paid for an order.
 *
 * <p>The band used to be 1% everywhere, "for rounding and FX drift". In one currency there is no drift,
 * and rounding is a cent, so all it bought was a discount: on the cart-first flow the client chooses
 * the amount, so anyone could pay 99% of a basket and the order went PAID. The band stays only where it
 * means something, across a conversion, because a rate that moves while the customer is on the
 * gateway's page must not flag them for paying what they were quoted.
 */
class PaidAmountPolicyTest {

    private final CurrencyExchangeService currency = mock(CurrencyExchangeService.class);
    private final PaidAmountPolicy policy = new PaidAmountPolicy(currency);

    private static Order order(String total, String orderCurrency) {
        Order order = new Order();
        order.setId(UUID.randomUUID());
        order.setTotalAmount(new BigDecimal(total));
        order.setCurrency(orderCurrency);
        return order;
    }

    /** Order-first: the transaction names its order, because the server set the amount from it. */
    private static PaymentTransaction orderFirst(String amount) {
        PaymentTransaction tx = cartFirst(amount);
        tx.setAppOrderId(UUID.randomUUID());
        return tx;
    }

    /** Cart-first: no order yet, and the amount is whatever the client asked to pay. */
    private static PaymentTransaction cartFirst(String amount) {
        PaymentTransaction tx = new PaymentTransaction();
        tx.setId(UUID.randomUUID());
        tx.setAmount(new BigDecimal(amount));
        tx.setCurrency("AED");
        return tx;
    }

    @Test
    void ninetyNinePercentOfAnAedOrderIsNotPayment() {
        // The exploit: 990 for a 1000 order. It went PAID.
        assertFalse(policy.covers(order("1000.00", "AED"), cartFirst("990.00")));
    }

    @Test
    void anythingShortOfRoundingIsNotPaymentEither() {
        assertFalse(policy.covers(order("1000.00", "AED"), cartFirst("999.98")));
    }

    @Test
    void theExactAmountCovers() {
        assertTrue(policy.covers(order("1000.00", "AED"), cartFirst("1000.00")));
        assertTrue(policy.covers(order("1000.00", "AED"), orderFirst("1000.00")));
    }

    @Test
    void aCentOfRoundingIsNotAnUnderpayment() {
        assertTrue(policy.covers(order("1000.00", "AED"), cartFirst("999.99")));
    }

    @Test
    void anOverpaymentCovers() {
        assertTrue(policy.covers(order("1000.00", "AED"), cartFirst("1000.50")));
    }

    @Test
    void creditIsTakenOffWhatIsDueExactly() {
        Order order = order("1000.00", "AED");
        order.setCreditApplied(new BigDecimal("400.00"));
        order.setCreditCurrency("AED");

        assertTrue(policy.covers(order, orderFirst("600.00")));
        assertFalse(policy.covers(order, orderFirst("594.00")));
    }

    @Test
    void aRateThatMovedWhileTheCustomerWasPayingIsNotAnUnderpayment() {
        // The risk this change must not create: charged 1000 AED at the old rate, and the same order
        // now converts to 1005 AED. They paid what they were quoted.
        when(currency.convert(any(), any(), any())).thenReturn(new BigDecimal("1005.00"));

        assertTrue(policy.covers(order("23000.00", "INR"), orderFirst("1000.00")));
    }

    @Test
    void aRealShortfallAcrossCurrenciesIsStillCaught() {
        when(currency.convert(any(), any(), any())).thenReturn(new BigDecimal("1050.00"));

        assertFalse(policy.covers(order("23000.00", "INR"), orderFirst("1000.00")));
    }

    @Test
    void withNoRateAnAmountTheServerSetIsTrusted() {
        // Order-first: the server charged the order's total and the webhook bound the amount. There is
        // nothing a rate would add, and an honest paid order must not stall behind a currency outage.
        when(currency.convert(any(), any(), any())).thenThrow(new IllegalStateException("provider down"));

        assertTrue(policy.covers(order("23000.00", "INR"), orderFirst("1000.00")));
    }

    @Test
    void withNoRateAnAmountTheClientChoseGoesToReview() {
        // Cart-first: nothing has checked this figure. The caller records it for a human.
        when(currency.convert(any(), any(), any())).thenThrow(new IllegalStateException("provider down"));

        assertFalse(policy.covers(order("23000.00", "INR"), cartFirst("1000.00")));
    }
}
