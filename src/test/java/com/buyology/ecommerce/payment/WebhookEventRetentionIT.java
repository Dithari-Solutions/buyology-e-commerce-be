package com.buyology.ecommerce.payment;

import com.buyology.ecommerce.payment.domain.PaymentWebhookEvent;
import com.buyology.ecommerce.payment.repository.PaymentWebhookEventRepository;
import com.buyology.ecommerce.quiqup.domain.QuiqupTestEvent;
import com.buyology.ecommerce.quiqup.repository.QuiqupTestEventRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** The retention statements against real Postgres: the row filters are the whole point of them. */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Testcontainers
class WebhookEventRetentionIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired PaymentWebhookEventRepository payments;
    @Autowired QuiqupTestEventRepository quiqup;
    @Autowired EntityManager entityManager;

    private void ageBy(String table, UUID id, Duration age) {
        entityManager.flush();
        entityManager.createNativeQuery("UPDATE " + table + " SET created_at = :at WHERE id = :id")
                .setParameter("at", Instant.now().minus(age))
                .setParameter("id", id)
                .executeUpdate();
    }

    private static final String SUMMARY = "{\"rejected\":true,\"sha256\":\"abc\",\"bytes\":12}";
    private static final String FULL_BODY = "{\"type\":\"TRANSACTION\",\"obj\":{\"id\":1}}";

    private UUID paymentEvent(boolean signed, Duration age) {
        return paymentEvent(signed, SUMMARY, age);
    }

    private UUID paymentEvent(boolean signed, String payload, Duration age) {
        PaymentWebhookEvent event = new PaymentWebhookEvent();
        event.setHmacValid(signed);
        event.setPayload(payload);
        event.setProcessed(signed);
        UUID id = payments.saveAndFlush(event).getId();
        ageBy("payment_webhook_events", id, age);
        return id;
    }

    private UUID quiqupEvent(Boolean verified, Duration age) {
        return quiqupEvent(verified, Boolean.TRUE.equals(verified) ? "{}" : SUMMARY, age);
    }

    private UUID quiqupEvent(Boolean verified, String payload, Duration age) {
        QuiqupTestEvent event = new QuiqupTestEvent();
        event.setHmacValid(verified);
        event.setPayload(payload);
        UUID id = quiqup.saveAndFlush(event).getId();
        ageBy("quiqup_test_events", id, age);
        return id;
    }

    @Test
    void onlyOldRejectedPaymentRowsGo() {
        UUID oldRejected = paymentEvent(false, Duration.ofDays(40));
        UUID recentRejected = paymentEvent(false, Duration.ofDays(1));
        UUID oldGenuine = paymentEvent(true, Duration.ofDays(4000));

        assertEquals(1, payments.deleteRejectedBefore(Instant.now().minus(Duration.ofDays(30)), 1000));

        entityManager.clear();
        assertFalse(payments.existsById(oldRejected));
        assertTrue(payments.existsById(recentRejected));
        assertTrue(payments.existsById(oldGenuine), "signed rows are the audit trail");
    }

    @Test
    void aFullBodyFromBeforeSummariesIsEvidenceAndStays() {
        // The previous image kept whole bodies. They may be the only record of what was forged, and
        // what happens to them is the owner's call, once the audits have read them.
        UUID oldFullBody = paymentEvent(false, FULL_BODY, Duration.ofDays(4000));
        UUID oldSummary = paymentEvent(false, Duration.ofDays(40));

        assertEquals(1, payments.deleteRejectedBefore(Instant.now().minus(Duration.ofDays(30)), 1000));

        entityManager.clear();
        assertTrue(payments.existsById(oldFullBody));
        assertFalse(payments.existsById(oldSummary));
    }

    @Test
    void anUnverifiedQuiqupDeliveryFromBeforeSummariesIsEvidenceAndStays() {
        // The previous image applied these to real orders when no signature was required, so a row
        // can be the only record of why an order moved or was refunded.
        UUID unchecked = quiqupEvent(null, "{\"event\":\"order.cancelled\"}", Duration.ofDays(40));
        UUID failed = quiqupEvent(false, "{\"event\":\"order.cancelled\"}", Duration.ofDays(40));
        UUID summary = quiqupEvent(false, Duration.ofDays(40));

        assertEquals(1, quiqup.deleteRejectedBefore(Instant.now().minus(Duration.ofDays(30)), 1000));

        entityManager.clear();
        assertTrue(quiqup.existsById(unchecked));
        assertTrue(quiqup.existsById(failed));
        assertFalse(quiqup.existsById(summary));
    }

    @Test
    void aBatchStopsAtItsLimit() {
        paymentEvent(false, Duration.ofDays(40));
        paymentEvent(false, Duration.ofDays(41));

        assertEquals(1, payments.deleteRejectedBefore(Instant.now().minus(Duration.ofDays(30)), 1));
    }

    @Test
    void quiqupRowsGoByTheirOwnWindows() {
        UUID oldFailed = quiqupEvent(false, Duration.ofDays(40));
        UUID oldUnchecked = quiqupEvent(null, Duration.ofDays(40));
        UUID oldVerified = quiqupEvent(true, Duration.ofDays(40));
        UUID olderVerified = quiqupEvent(true, Duration.ofDays(100));

        assertEquals(2, quiqup.deleteRejectedBefore(Instant.now().minus(Duration.ofDays(30)), 1000));
        assertEquals(1, quiqup.deleteVerifiedBefore(Instant.now().minus(Duration.ofDays(90)), 1000));

        entityManager.clear();
        assertFalse(quiqup.existsById(oldFailed));
        assertFalse(quiqup.existsById(oldUnchecked), "null means it could not be verified");
        assertTrue(quiqup.existsById(oldVerified));
        assertFalse(quiqup.existsById(olderVerified));
    }
}
