package com.buyology.ecommerce.payment.repository;

import com.buyology.ecommerce.payment.domain.PaymentTransaction;
import com.buyology.ecommerce.payment.domain.PaymentWebhookEvent;
import com.buyology.ecommerce.payment.enums.PaymentStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PaymentWebhookEventRepository extends JpaRepository<PaymentWebhookEvent, UUID> {

    List<PaymentWebhookEvent> findAllByTransaction(PaymentTransaction transaction);

    // Used for idempotency check before processing a webhook
    Optional<PaymentWebhookEvent> findFirstByProviderTxnIdAndProcessedTrue(String providerTxnId);

    List<PaymentWebhookEvent> findAllByProcessedFalseAndHmacValidTrue();

    /**
     * Whether a signed success for this order is still waiting on Paymob's word: the callback said paid,
     * the inquiry could not confirm it, and the attempt it named is still open.
     *
     * @param open    the attempt statuses that mean nothing has settled it since
     * @param waiting the audit row's error text for "ask again later"
     */
    @Query("""
            SELECT COUNT(e) > 0 FROM PaymentWebhookEvent e
            WHERE e.transaction.appOrderId = :orderId
              AND e.transaction.status IN :open
              AND e.hmacValid = true
              AND e.error IN :waiting
              AND e.createdAt >= :since
            """)
    boolean existsSuccessAwaitingConfirmation(@Param("orderId") UUID orderId,
                                              @Param("open") List<PaymentStatus> open,
                                              @Param("waiting") List<String> waiting,
                                              @Param("since") Instant since);

    /**
     * Deletes one batch of summaries of deliveries that failed their signature. Never a signed row:
     * those are the audit trail for disputes, reconciliation and the card backfills. Nor a whole body
     * kept by an image from before summaries, which is evidence until the owner says otherwise.
     *
     * <p>In batches so that the first run, over everything rejected so far, cannot hold one long
     * transaction. SKIP LOCKED because both replicas run this at the same moment.
     *
     * @return how many rows went
     */
    @Modifying
    @Transactional
    @Query(value = """
            DELETE FROM payment_webhook_events
            WHERE id IN (SELECT id FROM payment_webhook_events
                         WHERE hmac_valid = false AND created_at < :cutoff
                           AND payload ->> 'rejected' = 'true'
                         ORDER BY created_at
                         LIMIT :batch
                         FOR UPDATE SKIP LOCKED)
            """, nativeQuery = true)
    int deleteRejectedBefore(@Param("cutoff") Instant cutoff, @Param("batch") int batch);
}
