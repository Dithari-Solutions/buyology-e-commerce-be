package com.buyology.ecommerce.membership.repository;

import com.buyology.ecommerce.membership.domain.CreditUsage;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface CreditUsageRepository extends JpaRepository<CreditUsage, UUID> {

    List<CreditUsage> findByUserIdOrderByUsedAtDesc(UUID userId);

    List<CreditUsage> findByUserIdAndStatus(UUID userId, CreditUsage.Status status);

    List<CreditUsage> findByStatusAndDueAtBefore(CreditUsage.Status status, Instant cutoff);

    boolean existsByUserIdAndStatusIn(UUID userId, List<CreditUsage.Status> statuses);

    Optional<CreditUsage> findByPaymobIntentionId(String paymobIntentionId);

    Optional<CreditUsage> findByOrderId(UUID orderId);

    /** For crediting a repayment: two callbacks at once must not both read the same balance. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM CreditUsage u WHERE u.id = :id")
    Optional<CreditUsage> findWithLockById(@Param("id") UUID id);
}
