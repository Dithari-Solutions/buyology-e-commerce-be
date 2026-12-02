package com.buyology.ecommerce.membership.service;

import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.buyology.ecommerce.membership.domain.CreditPaybackAttempt;
import com.buyology.ecommerce.membership.domain.CreditUsage;
import com.buyology.ecommerce.membership.repository.CreditPaybackAttemptRepository;
import com.buyology.ecommerce.membership.repository.CreditUsageRepository;
import com.buyology.ecommerce.payment.config.PaymobProperties;
import com.buyology.ecommerce.payment.domain.PaymentMethodConfig;
import com.buyology.ecommerce.payment.domain.PaymentProvider;
import com.buyology.ecommerce.payment.enums.PaymentMethodType;
import com.buyology.ecommerce.payment.repository.PaymentMethodConfigRepository;
import com.buyology.ecommerce.payment.repository.PaymentProviderRepository;
import com.buyology.ecommerce.payment.service.PaymobClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Crediting a repayment must never give back more than is owed, on a debt that is still owed.
 *
 * <p>A wallet credit is spendable money: pay-with-credit settles orders with it. So the ceiling lives
 * here, where the balance is read under a lock, not in any one caller.
 */
class CreditPaybackServiceTest {

    private static final UUID USAGE = UUID.fromString("7d0f0000-0000-4000-8000-00000000abcd");
    private static final UUID USER = UUID.fromString("7d0f0000-0000-4000-8000-00000000beef");
    private static final String REFERENCE = "CRED-" + USAGE + "-1789000000000";

    private final CreditUsageRepository usages = mock(CreditUsageRepository.class);
    private final CreditPaybackAttemptRepository attempts = mock(CreditPaybackAttemptRepository.class);
    private final WalletService wallet = mock(WalletService.class);
    private final CurrencyExchangeService fx = mock(CurrencyExchangeService.class);
    private final PaymentProviderRepository providers = mock(PaymentProviderRepository.class);
    private final PaymentMethodConfigRepository methods = mock(PaymentMethodConfigRepository.class);
    private final PaymobClient paymob = mock(PaymobClient.class);
    private final PaymobProperties properties = new PaymobProperties();
    private final CreditPaybackService service = new CreditPaybackService(usages, attempts, wallet, fx,
            providers, methods, paymob, new ObjectMapper(), properties);

    private CreditUsage usage;

    @BeforeEach
    void setUp() {
        usage = new CreditUsage();
        ReflectionTestUtils.setField(usage, "id", USAGE);
        usage.setUserId(USER);
        usage.setAmount(new BigDecimal("1000.00"));
        usage.setPaidAmount(new BigDecimal("0.00"));
        usage.setCurrency("AED");
        usage.setStatus(CreditUsage.Status.OUTSTANDING);
        when(usages.findById(USAGE)).thenReturn(Optional.of(usage));
        when(usages.findWithLockById(USAGE)).thenReturn(Optional.of(usage));
    }

    private void assertNoCredit() {
        verify(wallet, never()).addCredit(any(), any(), any(), any());
    }

    @Test
    void aPartPaymentIsCreditedAndLeavesTheRestOwed() {
        assertEquals(0, service.markPaid(REFERENCE, new BigDecimal("400.00")).compareTo(new BigDecimal("400.00")));

        assertEquals(CreditUsage.Status.PARTIAL, usage.getStatus());
        assertEquals(0, usage.getPaidAmount().compareTo(new BigDecimal("400.00")));
        verify(wallet).addCredit(eq(USER), argThat(v -> v.compareTo(new BigDecimal("400.00")) == 0), any(),
                eq("PAYMOB:" + REFERENCE));
    }

    @Test
    void theFullAmountClosesTheDebt() {
        service.markPaid(REFERENCE, new BigDecimal("1000.00"));

        assertEquals(CreditUsage.Status.PAID, usage.getStatus());
        assertNotNull(usage.getPaidAt());
    }

    @Test
    void creditStopsAtWhatIsOutstanding() {
        // 500,020.26 against a debt of 1,000: the rest must not become spendable wallet money.
        BigDecimal credited = service.markPaid(REFERENCE, new BigDecimal("500020.26"));

        assertEquals(0, credited.compareTo(new BigDecimal("1000.00")));
        verify(wallet).addCredit(eq(USER), argThat(v -> v.compareTo(new BigDecimal("1000.00")) == 0), any(), any());
        assertEquals(0, usage.getPaidAmount().compareTo(new BigDecimal("1000.00")));
        assertEquals(CreditUsage.Status.PAID, usage.getStatus());
    }

    @Test
    void creditStopsAtTheRemainderOfAPartlyPaidDebt() {
        usage.setPaidAmount(new BigDecimal("900.00"));
        usage.setStatus(CreditUsage.Status.PARTIAL);

        service.markPaid(REFERENCE, new BigDecimal("500.00"));

        verify(wallet).addCredit(eq(USER), argThat(v -> v.compareTo(new BigDecimal("100.00")) == 0), any(), any());
    }

    @Test
    void aReversedDebtIsNeverCredited() {
        // The order was cancelled and the credit already returned, so crediting again is free money.
        usage.setStatus(CreditUsage.Status.REVERSED);

        assertEquals(0, service.markPaid(REFERENCE, new BigDecimal("50.00")).signum());

        assertNoCredit();
        assertEquals(CreditUsage.Status.REVERSED, usage.getStatus());
    }

    @Test
    void aClosedDebtIsNeverCredited() {
        usage.setStatus(CreditUsage.Status.PAID);

        assertEquals(0, service.markPaid(REFERENCE, new BigDecimal("50.00")).signum());

        assertNoCredit();
    }

    @Test
    void theBalanceIsReadUnderALock() {
        service.markPaid(REFERENCE, new BigDecimal("50.00"));

        verify(usages).findWithLockById(USAGE);
        verify(usages, never()).findById(USAGE);
    }

    @Test
    void anUnreadableReferenceCreditsNothing() {
        assertEquals(0, service.markPaid("CRED-not-a-uuid", new BigDecimal("50.00")).signum());
        assertEquals(0, service.markPaid("anything-else", new BigDecimal("50.00")).signum());

        assertNoCredit();
    }

    @Test
    void openingACheckoutStoresThePaymobOrderAndTheExactAmount() {
        PaymentProvider provider = new PaymentProvider();
        provider.setBaseUrl("https://uae.paymob.com");
        when(providers.findFirstByIsActiveTrue()).thenReturn(Optional.of(provider));
        PaymentMethodConfig card = new PaymentMethodConfig();
        card.setIntegrationId("123");
        when(methods.findByProviderAndMethodTypeAndIsActiveTrue(provider, PaymentMethodType.CARD))
                .thenReturn(Optional.of(card));
        when(paymob.createIntention(any(), any(), anyLong(), any(), anyInt(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new PaymobClient.IntentionResult("intention", "client-secret", 555666777L));

        service.initiatePayback(USER, USAGE, new BigDecimal("50.00"), "member@example.com");

        ArgumentCaptor<CreditPaybackAttempt> saved = ArgumentCaptor.forClass(CreditPaybackAttempt.class);
        verify(attempts).save(saved.capture());
        assertEquals(555666777L, saved.getValue().getPaymobOrderId());
        assertEquals(5000L, saved.getValue().getAmountCents());
        assertEquals("AED", saved.getValue().getCurrency());
        assertEquals(USAGE, saved.getValue().getUsageId());
        assertTrue(saved.getValue().getMerchantOrderId().startsWith("CRED-" + USAGE));
    }

    @Test
    void aReversedDebtCannotBePaidBack() {
        // Nothing is owed, so a checkout here could only take money that no credit would follow.
        usage.setStatus(CreditUsage.Status.REVERSED);

        assertEquals(409, service.initiatePayback(USER, USAGE, new BigDecimal("50.00"), null).getStatusCode().value());

        verifyNoInteractions(paymob);
    }

    @Test
    void anIntentionWithNoPaymobOrderIdStillOpensTheCheckout() {
        PaymentProvider provider = new PaymentProvider();
        when(providers.findFirstByIsActiveTrue()).thenReturn(Optional.of(provider));
        PaymentMethodConfig card = new PaymentMethodConfig();
        card.setIntegrationId("123");
        when(methods.findByProviderAndMethodTypeAndIsActiveTrue(provider, PaymentMethodType.CARD))
                .thenReturn(Optional.of(card));
        when(paymob.createIntention(any(), any(), anyLong(), any(), anyInt(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new PaymobClient.IntentionResult("intention", "client-secret", null));

        assertEquals(200, service.initiatePayback(USER, USAGE, new BigDecimal("50.00"), null).getStatusCode().value());

        verify(attempts, never()).save(any());
    }
}
