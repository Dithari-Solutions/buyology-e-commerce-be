package com.buyology.ecommerce.auth.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.buyology.ecommerce.auth.domain.MfaRecoveryCode;

public interface MfaRecoveryCodeRepository extends JpaRepository<MfaRecoveryCode, UUID> {

    Optional<MfaRecoveryCode> findByUserIdAndCodeHashAndUsedFalse(UUID userId, String codeHash);

    List<MfaRecoveryCode> findByUserId(UUID userId);

    @Modifying
    @Query("delete from MfaRecoveryCode r where r.userId = :userId")
    int deleteByUserId(@Param("userId") UUID userId);

    /**
     * Spends a recovery code, or returns 0 when it already was. One statement, so two sign-ins carrying the
     * same code at the same moment cannot both get through, which reading it and saving it allowed.
     */
    @Modifying
    @Query("update MfaRecoveryCode r set r.used = true, r.usedAt = :now where r.id = :id and r.used = false")
    int claim(@Param("id") UUID id, @Param("now") Instant now);
}
