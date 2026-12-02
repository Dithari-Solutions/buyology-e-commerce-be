package com.buyology.ecommerce.payment.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.buyology.ecommerce.payment.domain.PaymentMethodConfig;
import com.buyology.ecommerce.payment.domain.PaymentProvider;
import com.buyology.ecommerce.payment.domain.PaymentTransaction;
import com.buyology.ecommerce.payment.dto.CourierFeeChargeRequest;
import com.buyology.ecommerce.payment.enums.PaymentMethodType;
import com.buyology.ecommerce.payment.repository.PaymentMethodConfigRepository;
import com.buyology.ecommerce.payment.repository.PaymentProviderRepository;
import com.buyology.ecommerce.payment.repository.PaymentTransactionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The refund, repair and sell courier fees take a client's return URL too. */
class CourierFeeRedirectTest {

    private final Object[] mocks;
    private final PaymentService service;

    CourierFeeRedirectTest() throws Exception {
        Constructor<?> ctor = PaymentService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        mocks = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            mocks[i] = types[i] == boolean.class ? Boolean.TRUE
                    : types[i] == ObjectMapper.class ? new ObjectMapper() : mock(types[i]);
        }
        service = (PaymentService) ctor.newInstance(mocks);
    }

    private <T> T first(Class<T> type) {
        for (Object m : mocks) {
            if (type.isInstance(m)) return type.cast(m);
        }
        throw new IllegalStateException("no constructor parameter of type " + type);
    }

    @Test
    void paymobGetsWhatThePolicyAllows() {
        UUID credential = UUID.randomUUID();
        AuthCredentials payer = new AuthCredentials();
        payer.setUserId(UUID.randomUUID());
        when(first(AuthCredentialRepository.class).findById(credential)).thenReturn(Optional.of(payer));

        PaymentProvider provider = new PaymentProvider();
        provider.setSecretKey("secret");
        provider.setBaseUrl("https://uae.paymob.com");
        when(first(PaymentProviderRepository.class).findFirstByIsActiveTrue()).thenReturn(Optional.of(provider));
        PaymentMethodConfig card = new PaymentMethodConfig();
        card.setProvider(provider);
        card.setIntegrationId("123");
        when(first(PaymentMethodConfigRepository.class)
                .findByProviderAndMethodTypeAndIsActiveTrue(provider, PaymentMethodType.CARD))
                .thenReturn(Optional.of(card));
        when(first(CurrencyExchangeService.class).convert(any(), any(), any())).thenReturn(new BigDecimal("15.00"));

        PaymentTransaction[] saved = new PaymentTransaction[1];
        PaymentTransactionRepository transactions = first(PaymentTransactionRepository.class);
        when(transactions.save(any())).thenAnswer(inv -> {
            PaymentTransaction tx = inv.getArgument(0);
            if (tx.getId() == null) tx.setId(UUID.randomUUID());
            saved[0] = tx;
            return tx;
        });
        when(transactions.findById(any())).thenAnswer(inv -> Optional.ofNullable(saved[0]));
        String[] sentToPaymob = new String[1];
        when(first(PaymobClient.class).createIntention(anyString(), anyString(), anyLong(), anyString(), anyInt(),
                anyString(), any(), any(), any(), any(), any())).thenAnswer(inv -> {
                    sentToPaymob[0] = inv.getArgument(10);
                    return new PaymobClient.IntentionResult("intention", "client-secret", 412345678L);
                });
        when(first(PaymentRedirectPolicy.class).resolve("https://evil.example/phish"))
                .thenReturn("https://buyology.online/en/payment/callback");

        service.initiateCourierFeePayment(new CourierFeeChargeRequest(UUID.randomUUID(), null, null, credential,
                new BigDecimal("15.00"), "AED", "shopper@example.com", null, "Shopper One",
                "https://evil.example/phish"));

        assertEquals("https://buyology.online/en/payment/callback", sentToPaymob[0]);
    }
}
