package com.buyology.ecommerce.payment;

import com.buyology.ecommerce.payment.domain.PaymentMethodConfig;
import com.buyology.ecommerce.payment.domain.PaymentProvider;
import com.buyology.ecommerce.payment.domain.PaymentTransaction;
import com.buyology.ecommerce.payment.domain.PaymentWebhookEvent;
import com.buyology.ecommerce.payment.enums.PaymentMethodType;
import com.buyology.ecommerce.payment.enums.PaymentStatus;
import com.buyology.ecommerce.payment.repository.PaymentWebhookEventRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** The hold on a second charge against real Postgres: the row filters are all of what it does. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Testcontainers
class SuccessAwaitingConfirmationIT {

    private static final List<PaymentStatus> OPEN = List.of(PaymentStatus.PENDING, PaymentStatus.PROCESSING);
    private static final String WAITING = "Paymob could not be asked to confirm this payment";

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired PaymentWebhookEventRepository events;
    @Autowired EntityManager entityManager;

    private final UUID order = UUID.randomUUID();
    private PaymentMethodConfig card;

    @BeforeEach
    void aPaymentMethod() {
        PaymentProvider paymob = new PaymentProvider();
        paymob.setName("paymob-" + UUID.randomUUID());
        paymob.setHmacSecret("secret");
        paymob.setBaseUrl("https://gateway.invalid");
        entityManager.persist(paymob);
        card = new PaymentMethodConfig();
        card.setProvider(paymob);
        card.setMethodType(PaymentMethodType.CARD);
        card.setIntegrationId("1");
        card.setCurrency("AED");
        entityManager.persist(card);
    }

    private PaymentTransaction attempt(UUID forOrder, PaymentStatus status) {
        PaymentTransaction tx = new PaymentTransaction();
        tx.setAppOrderId(forOrder);
        tx.setMethodConfig(card);
        tx.setMethodType(PaymentMethodType.CARD);
        tx.setAmount(new BigDecimal("100.00"));
        tx.setAmountCents(10_000L);
        tx.setCurrency("AED");
        tx.setStatus(status);
        entityManager.persist(tx);
        return tx;
    }

    private void callback(PaymentTransaction tx, boolean signed, String error, Duration age) {
        PaymentWebhookEvent event = new PaymentWebhookEvent();
        event.setTransaction(tx);
        event.setHmacValid(signed);
        event.setPayload("{}");
        event.setError(error);
        UUID id = events.saveAndFlush(event).getId();
        entityManager.createNativeQuery("UPDATE payment_webhook_events SET created_at = :at WHERE id = :id")
                .setParameter("at", Instant.now().minus(age))
                .setParameter("id", id)
                .executeUpdate();
    }

    private boolean held(UUID forOrder) {
        return events.existsSuccessAwaitingConfirmation(forOrder, OPEN, List.of(WAITING),
                Instant.now().minus(Duration.ofHours(24)));
    }

    @Test
    void aSignedSuccessPaymobCouldNotConfirmHoldsTheOrder() {
        callback(attempt(order, PaymentStatus.PENDING), true, WAITING, Duration.ofMinutes(2));

        assertTrue(held(order));
    }

    @Test
    void anInstalmentStillSettlingIsHeldToo() {
        callback(attempt(order, PaymentStatus.PROCESSING), true, WAITING, Duration.ofMinutes(2));

        assertTrue(held(order));
    }

    @Test
    void anOrderNoCallbackReachedIsNotHeld() {
        attempt(order, PaymentStatus.PENDING);

        assertFalse(held(order));
    }

    @Test
    void aForgedCallbackHoldsNothing() {
        // Otherwise anyone could post a failed signature naming an order and stop its customer paying.
        callback(attempt(order, PaymentStatus.PENDING), false, WAITING, Duration.ofMinutes(2));

        assertFalse(held(order));
    }

    @Test
    void aRefusalIsNotAWait() {
        callback(attempt(order, PaymentStatus.PENDING), true, "Paymob's record does not match this payment",
                Duration.ofMinutes(2));

        assertFalse(held(order));
    }

    @Test
    void anAttemptThatHasSettledEitherWayHoldsNothing() {
        callback(attempt(order, PaymentStatus.FAILED), true, WAITING, Duration.ofMinutes(2));

        assertFalse(held(order));
    }

    @Test
    void theHoldLapses() {
        callback(attempt(order, PaymentStatus.PENDING), true, WAITING, Duration.ofHours(25));

        assertFalse(held(order));
    }

    @Test
    void anotherOrdersAttemptHoldsNothing() {
        callback(attempt(UUID.randomUUID(), PaymentStatus.PENDING), true, WAITING, Duration.ofMinutes(2));

        assertFalse(held(order));
    }
}
