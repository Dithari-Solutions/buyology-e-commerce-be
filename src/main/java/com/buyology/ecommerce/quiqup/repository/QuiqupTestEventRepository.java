package com.buyology.ecommerce.quiqup.repository;

import com.buyology.ecommerce.quiqup.domain.QuiqupTestEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface QuiqupTestEventRepository extends JpaRepository<QuiqupTestEvent, UUID> {

    /** Most recent webhook events first, capped for the admin testing view. */
    List<QuiqupTestEvent> findTop100ByOrderByCreatedAtDesc();

    /**
     * Deletes one batch of summaries of deliveries that did not verify: a false signature, or null when
     * none could be checked. Batched and SKIP LOCKED as in PaymentWebhookEventRepository.
     *
     * <p>Summaries only. An image from before them kept whole bodies and applied unverified deliveries
     * to real orders, so such a row can be the only record of why an order moved or was refunded.
     */
    @Modifying
    @Transactional
    @Query(value = """
            DELETE FROM quiqup_test_events
            WHERE id IN (SELECT id FROM quiqup_test_events
                         WHERE hmac_valid IS NOT TRUE AND created_at < :cutoff
                           AND payload ->> 'rejected' = 'true'
                         ORDER BY created_at
                         LIMIT :batch
                         FOR UPDATE SKIP LOCKED)
            """, nativeQuery = true)
    int deleteRejectedBefore(@Param("cutoff") Instant cutoff, @Param("batch") int batch);

    /** Deletes one batch of verified deliveries, whose payloads hold recipients' names and addresses. */
    @Modifying
    @Transactional
    @Query(value = """
            DELETE FROM quiqup_test_events
            WHERE id IN (SELECT id FROM quiqup_test_events
                         WHERE hmac_valid = true AND created_at < :cutoff
                         ORDER BY created_at
                         LIMIT :batch
                         FOR UPDATE SKIP LOCKED)
            """, nativeQuery = true)
    int deleteVerifiedBefore(@Param("cutoff") Instant cutoff, @Param("batch") int batch);
}
