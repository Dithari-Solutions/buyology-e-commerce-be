package com.buyology.ecommerce.payment.repository;

import com.buyology.ecommerce.payment.domain.ProcessedWebhookEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.UUID;

@Repository
public interface ProcessedWebhookEventRepository extends JpaRepository<ProcessedWebhookEvent, UUID> {

    /**
     * Claims an event key, in the caller's transaction.
     *
     * <p>A conflict is a row count here, not an error. A failed INSERT, even one caught in Java,
     * leaves the surrounding transaction rollback-only, so a duplicate delivery answered 500 and
     * was sent again. A second delivery in flight waits on this statement until the first commits
     * or rolls back, so the loser sees 0 and a rollback frees the key for Paymob's retry.
     *
     * <p>No conflict target on purpose. This table comes from Hibernate, not a migration, and
     * naming the column would turn a missing constraint into an error on every payment.
     *
     * @return 1 when this call claimed the key, 0 when it was already claimed
     */
    @Modifying
    @Query(value = """
            INSERT INTO processed_webhook_events (id, event_key, created_at)
            VALUES (:id, :eventKey, :createdAt)
            ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    int claim(@Param("id") UUID id, @Param("eventKey") String eventKey, @Param("createdAt") Instant createdAt);

    boolean existsByEventKey(String eventKey);
}
