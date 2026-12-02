package com.buyology.ecommerce.payment.service;

import com.buyology.ecommerce.payment.domain.PaymentProvider;
import com.buyology.ecommerce.payment.domain.PaymentTransaction;
import com.buyology.ecommerce.payment.enums.PaymentStatus;
import com.buyology.ecommerce.payment.repository.PaymentProviderRepository;
import com.buyology.ecommerce.payment.repository.PaymentTransactionRepository;
import com.buyology.ecommerce.payment.repository.ProcessedWebhookEventRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.SmartTransactionObject;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * A repeat delivery of the same event must be skipped, and the delivery must still succeed.
 *
 * <p>The old guard caught the unique-key error from {@code saveAndFlush} inside the webhook's own
 * transaction. The repository call had already marked that transaction rollback-only, so the commit
 * failed and Paymob got a 500 for an event it had delivered perfectly well. The ledger double below
 * behaves the way {@code SimpleJpaRepository} does when an exception crosses its joined transaction.
 */
class WebhookDuplicateDeliveryTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String HMAC_SECRET = "test-hmac-secret";
    private static final long PAYMOB_ORDER = 412345678L;

    private final FakeTransactions transactions = new FakeTransactions();
    private final Object[] mocks;
    private final PaymentService service;
    private final ProcessedWebhookEventRepository ledger;
    private final PaymentTransactionRepository txRepo;
    private final PaymobClient paymob;
    private final PaymentTransaction tx = new PaymentTransaction();

    WebhookDuplicateDeliveryTest() throws Exception {
        Constructor<?> ctor = PaymentService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        mocks = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            mocks[i] = types[i] == boolean.class ? Boolean.TRUE
                    : types[i] == ObjectMapper.class ? JSON : mock(types[i]);
        }
        service = (PaymentService) ctor.newInstance(mocks);
        ReflectionTestUtils.setField(service, "entityManager", mock(EntityManager.class));
        ledger = first(ProcessedWebhookEventRepository.class);
        txRepo = first(PaymentTransactionRepository.class);
        paymob = first(PaymobClient.class);
    }

    private <T> T first(Class<T> type) {
        for (Object m : mocks) {
            if (type.isInstance(m)) return type.cast(m);
        }
        throw new IllegalStateException("no constructor parameter of type " + type);
    }

    @BeforeEach
    void setUp() {
        PaymentProvider provider = new PaymentProvider();
        provider.setHmacSecret(HMAC_SECRET);
        provider.setSecretKey("secret");
        provider.setApiKey("api-key");
        provider.setBaseUrl("https://uae.paymob.com");
        when(first(PaymentProviderRepository.class).findFirstByIsActiveTrue()).thenReturn(Optional.of(provider));

        tx.setId(UUID.randomUUID());
        tx.setStatus(PaymentStatus.SUCCESS);
        tx.setAmountCents(189900L);
        tx.setCurrency("AED");
        tx.setPaymobOrderId(PAYMOB_ORDER);
        when(txRepo.findByPaymobOrderId(PAYMOB_ORDER)).thenReturn(Optional.of(tx));
        when(txRepo.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

        // What a real saveAndFlush does with a repeated key: the exception crosses the repository's
        // transactional boundary, which marks the transaction it joined rollback-only.
        when(ledger.saveAndFlush(any())).thenAnswer(inv -> {
            transactions.current.rollbackOnly = true;
            throw new DataIntegrityViolationException("duplicate key uq_processed_webhook_event_key");
        });
    }

    private static String callback() {
        return "{\"type\":\"TRANSACTION\",\"obj\":{\"id\":36914143,\"success\":true,\"pending\":false,"
                + "\"amount_cents\":189900,\"currency\":\"AED\",\"order\":{\"id\":" + PAYMOB_ORDER + "}}}";
    }

    private static String signatureOf(String payload) throws Exception {
        JsonNode obj = JSON.readTree(payload).get("obj");
        Mac mac = Mac.getInstance("HmacSHA512");
        mac.init(new SecretKeySpec(HMAC_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
        return HexFormat.of().formatHex(
                mac.doFinal(PaymobHmacValidator.buildConcatString(obj).getBytes(StandardCharsets.UTF_8)));
    }

    /** Runs the handler the way the proxy does, so a rollback-only transaction fails its commit. */
    private void deliver(String payload) throws Exception {
        String signature = signatureOf(payload);
        new TransactionTemplate(transactions).executeWithoutResult(
                status -> service.handleWebhook(payload, signature));
    }

    @Test
    void aDuplicateIsSkippedAndTheDeliveryStillSucceeds() {
        when(ledger.claim(any(), eq("36914143:success"), any())).thenReturn(0);

        assertDoesNotThrow(() -> deliver(callback()),
                "a repeat delivery is not a failure, and must not answer 500");
    }

    @Test
    void aDuplicateChangesNothing() throws Exception {
        tx.setStatus(PaymentStatus.PROCESSING);
        when(paymob.getTransaction(any(), any(), any(), eq("36914143")))
                .thenReturn(JSON.readTree(callback()).get("obj"));
        when(ledger.claim(any(), any(), any())).thenReturn(0);

        deliver(callback());

        assertEquals(PaymentStatus.PROCESSING, tx.getStatus(), "the first delivery owns this event");
        verify(txRepo, never()).saveAndFlush(any());
    }

    @Test
    void theFirstDeliveryClaimsTheKeyAndIsApplied() throws Exception {
        tx.setStatus(PaymentStatus.PENDING);
        when(paymob.getTransaction(any(), any(), any(), eq("36914143")))
                .thenReturn(JSON.readTree(callback()).get("obj"));
        when(ledger.claim(any(), eq("36914143:success"), any())).thenReturn(1);

        deliver(callback());

        assertEquals(PaymentStatus.SUCCESS, tx.getStatus());
        verify(ledger).claim(any(), eq("36914143:success"), any());
    }

    /** A transaction manager with nothing behind it, keeping only the rollback-only flag. */
    private static final class FakeTransactions extends AbstractPlatformTransactionManager {

        private static final class FakeTransaction implements SmartTransactionObject {
            boolean rollbackOnly;

            @Override public boolean isRollbackOnly() { return rollbackOnly; }
            @Override public void flush() { }
        }

        FakeTransaction current;

        @Override protected Object doGetTransaction() {
            current = new FakeTransaction();
            return current;
        }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) { }
        @Override protected void doCommit(DefaultTransactionStatus status) { }
        @Override protected void doRollback(DefaultTransactionStatus status) { }
    }
}
