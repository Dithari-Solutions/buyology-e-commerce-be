package com.buyology.ecommerce.auth.repository;

import com.buyology.ecommerce.auth.domain.EmailOtp;
import com.buyology.ecommerce.auth.domain.EmailOtp.OtpType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface EmailOtpRepository extends JpaRepository<EmailOtp, UUID> {

    // ── Type-aware lookups (preferred) ────────────────────────────────────────

    /**
     * Returns the most recent unused OTP for a given email + flow type.
     * Used for verification and rate-limit checks.
     */
    Optional<EmailOtp> findTopByEmailAndUsedFalseAndTypeOrderByCreatedAtDesc(
            String email, OtpType type);

    /** The newest code for this email and flow, used or not, which is what the resend cooldown runs from. */
    Optional<EmailOtp> findTopByEmailAndTypeOrderByCreatedAtDesc(String email, OtpType type);

    /** The newest live code issued to one client, identified by the hash of its signup cookie. */
    Optional<EmailOtp> findTopByEmailAndUsedFalseAndTypeAndClientNonceHashOrderByCreatedAtDesc(
            String email, OtpType type, String clientNonceHash);

    /**
     * Spends one guess on a code, or returns 0 when none are left. One statement, so parallel requests
     * cannot all read the same count and share a guess: the row lock makes them queue.
     */
    @Modifying
    @Transactional
    @Query("UPDATE EmailOtp e SET e.attempts = e.attempts + 1 " +
           "WHERE e.id = :id AND e.used = false AND e.attempts < :maxAttempts")
    int claimAttempt(@Param("id") UUID id, @Param("maxAttempts") int maxAttempts);

    // ── Legacy lookup (kept for backward compat — no new code should call this) ─

    Optional<EmailOtp> findTopByEmailAndUsedFalseOrderByCreatedAtDesc(String email);

    // ── Bulk operations ───────────────────────────────────────────────────────

    /**
     * Invalidate all unused OTPs for a specific email + type before issuing a new one.
     * Scoped to a single type so signup and password-reset OTPs don't cancel each other.
     */
    @Modifying
    @Transactional
    @Query("UPDATE EmailOtp e SET e.used = true WHERE e.email = :email AND e.type = :type AND e.used = false")
    void invalidateAllForEmailAndType(@Param("email") String email, @Param("type") OtpType type);

    /** Original invalidation — invalidates ALL types. Kept for backward compatibility. */
    @Modifying
    @Transactional
    @Query("UPDATE EmailOtp e SET e.used = true WHERE e.email = :email AND e.used = false")
    void invalidateAllForEmail(@Param("email") String email);

    /** Delete all expired OTP records (called by the scheduled cleanup job). */
    @Modifying
    @Transactional
    @Query("DELETE FROM EmailOtp e WHERE e.expiresAt < :cutoff")
    int deleteExpiredBefore(@Param("cutoff") Instant cutoff);
}
