package com.buyology.ecommerce.distributor.payment.repository;

import com.buyology.ecommerce.distributor.payment.domain.DistributorStripeEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface DistributorStripeEventRepository extends JpaRepository<DistributorStripeEvent, UUID> {

    /**
     * Claims an event id in the caller's transaction: 1 when this delivery is the first, 0 when the event
     * was already handled (or is being handled by a concurrent delivery, which this waits for). A conflict
     * is a row count, not an error, so it never leaves the transaction rollback-only.
     */
    @Modifying
    @Query(value = """
            INSERT INTO distributor_stripe_events (id, event_id, event_type, payment_intent_id, outcome, received_at)
            VALUES (:id, :eventId, :eventType, :paymentIntentId, NULL, :receivedAt)
            ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    int claim(@Param("id") UUID id, @Param("eventId") String eventId, @Param("eventType") String eventType,
              @Param("paymentIntentId") String paymentIntentId, @Param("receivedAt") Instant receivedAt);

    Optional<DistributorStripeEvent> findByEventId(String eventId);
}
