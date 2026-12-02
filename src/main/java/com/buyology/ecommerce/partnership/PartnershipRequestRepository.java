package com.buyology.ecommerce.partnership;

import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.*;

public interface PartnershipRequestRepository extends JpaRepository<PartnershipRequest, UUID> {
    @Modifying
    @Query(value="INSERT INTO partnership_requests (id, payload, market, contact_email_hash, status, created_at, email_status, email_attempts, next_email_attempt) VALUES (:id, :payload, :market, :emailHash, 'NEW', CURRENT_TIMESTAMP, 'PENDING', 0, CURRENT_TIMESTAMP) ON CONFLICT (id) DO NOTHING", nativeQuery=true)
    int insertOnce(@Param("id") UUID id, @Param("payload") String payload, @Param("market") String market, @Param("emailHash") String emailHash);
    /** Whether this address was already sent a confirmation since {@code since}. JPQL, so pending changes are flushed first. */
    boolean existsByContactEmailHashAndEmailSentAtAfter(String contactEmailHash, java.time.Instant since);
    @Modifying
    @Query(value="DELETE FROM partnership_requests WHERE created_at < :cutoff", nativeQuery=true)
    int deleteCreatedBefore(@Param("cutoff") java.time.Instant cutoff);
    Page<PartnershipRequest> findAllByOrderByCreatedAtDesc(Pageable pageable);
    Page<PartnershipRequest> findAllByMarketOrderByCreatedAtDesc(String market, Pageable pageable);
    Page<PartnershipRequest> findAllByMarketIsNullOrderByCreatedAtDesc(Pageable pageable);
    @Query(value="SELECT * FROM partnership_requests WHERE email_status = 'PENDING' AND next_email_attempt <= CURRENT_TIMESTAMP ORDER BY created_at LIMIT 10 FOR UPDATE SKIP LOCKED", nativeQuery=true)
    List<PartnershipRequest> lockPendingEmails();
}
