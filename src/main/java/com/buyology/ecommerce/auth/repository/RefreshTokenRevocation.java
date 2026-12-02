package com.buyology.ecommerce.auth.repository;

import com.buyology.ecommerce.auth.domain.RefreshToken;

import java.time.Instant;

/**
 * Why a refresh token stands revoked, and since when, as the table says now.
 *
 * <p>Its own query rather than a re-read of the entity: on a request's open session, reading a token
 * again hands back the object loaded earlier, with the state it had then.
 */
public record RefreshTokenRevocation(RefreshToken.RevokeReason reason, Instant revokedAt) {
}
