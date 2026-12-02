package com.buyology.ecommerce.auth.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.RefreshToken;

@Repository
public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

    Optional<RefreshToken> findByToken(String token);

    List<RefreshToken> findAllByAuthCredential(AuthCredentials authCredentials);

    List<RefreshToken> findByAuthCredentialAndRevokedFalse(AuthCredentials authCredentials);

    void deleteByExpiresAtBefore(Instant cutoff);

    /**
     * Takes a live token for one rotation. The reason on the row is the point of doing this in one
     * statement: a write from an earlier read would put ROTATED over a reset's or a logout's reason, and
     * that alone reopens the reuse grace for the very token they ended.
     *
     * @return 1 if this caller has it; 0 if it was revoked first, by a parallel rotation or on purpose
     */
    @Modifying
    @Transactional
    @Query("UPDATE RefreshToken r SET r.revoked = true, " +
           "r.revokeReason = com.buyology.ecommerce.auth.domain.RefreshToken.RevokeReason.ROTATED, " +
           "r.familyId = :familyId, r.sessionStartedAt = :sessionStartedAt, r.updatedAt = :now " +
           "WHERE r = :token AND r.revoked = false")
    int claimForRotation(
            @Param("token") RefreshToken token,
            @Param("familyId") UUID familyId,
            @Param("sessionStartedAt") Instant sessionStartedAt,
            @Param("now") Instant now);

    @Query("SELECT new com.buyology.ecommerce.auth.repository.RefreshTokenRevocation(r.revokeReason, r.updatedAt) " +
           "FROM RefreshToken r WHERE r = :token")
    Optional<RefreshTokenRevocation> findRevocation(@Param("token") RefreshToken token);

    /**
     * Ends every session of a credential: after a password reset, or when staff act on the account.
     * Returns how many sessions were live.
     *
     * <p>Two steps because tokens rotated in the last moments are still inside the reuse grace. Left
     * alone, one of them would mint a fresh pair straight after the reset that was meant to end it.
     */
    default int revokeSessions(AuthCredentials cred, RefreshToken.RevokeReason reason, Instant now) {
        closeRotationGrace(cred, reason, now);
        return revokeAllActiveByAuthCredential(cred, reason, now);
    }

    @Modifying
    @Transactional
    @Query("UPDATE RefreshToken r SET r.revoked = true, r.revokeReason = :reason, r.updatedAt = :now " +
           "WHERE r.authCredential = :cred AND r.revoked = false")
    int revokeAllActiveByAuthCredential(
            @Param("cred") AuthCredentials cred,
            @Param("reason") RefreshToken.RevokeReason reason,
            @Param("now") Instant now);

    /** Re-labels already rotated tokens, so the grace no longer applies to them. */
    @Modifying
    @Transactional
    @Query("UPDATE RefreshToken r SET r.revokeReason = :reason, r.updatedAt = :now " +
           "WHERE r.authCredential = :cred AND r.revoked = true AND (r.revokeReason IS NULL " +
           "OR r.revokeReason = com.buyology.ecommerce.auth.domain.RefreshToken.RevokeReason.ROTATED)")
    int closeRotationGrace(
            @Param("cred") AuthCredentials cred,
            @Param("reason") RefreshToken.RevokeReason reason,
            @Param("now") Instant now);

    /**
     * Ends one session: every token rotated out of the same sign-in, including rotated ones still
     * inside the reuse grace. Other devices have their own family and are not touched.
     */
    @Modifying
    @Transactional
    @Query("UPDATE RefreshToken r SET r.revoked = true, r.revokeReason = :reason, r.updatedAt = :now " +
           "WHERE r.familyId = :familyId AND (r.revoked = false OR r.revokeReason IS NULL " +
           "OR r.revokeReason = com.buyology.ecommerce.auth.domain.RefreshToken.RevokeReason.ROTATED)")
    int revokeFamily(
            @Param("familyId") UUID familyId,
            @Param("reason") RefreshToken.RevokeReason reason,
            @Param("now") Instant now);
}
