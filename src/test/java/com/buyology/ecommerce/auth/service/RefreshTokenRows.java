package com.buyology.ecommerce.auth.service;

import com.buyology.ecommerce.auth.domain.RefreshToken;
import com.buyology.ecommerce.auth.domain.RefreshToken.RevokeReason;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRevocation;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** The two statements a rotation depends on, doing to a row what the table does, for tests with no database. */
public final class RefreshTokenRows {

    private RefreshTokenRows() {
    }

    public static void behaveLikeTheTable(RefreshTokenRepository repository) {
        when(repository.claimForRotation(any(), any(), any(), any())).thenAnswer(call -> {
            RefreshToken row = call.getArgument(0);
            if (row.isRevoked()) {
                return 0;
            }
            row.setFamilyId(call.<UUID>getArgument(1));
            row.setSessionStartedAt(call.<Instant>getArgument(2));
            row.revoke(RevokeReason.ROTATED);
            return 1;
        });
        when(repository.findRevocation(any())).thenAnswer(call -> {
            RefreshToken row = call.getArgument(0);
            return Optional.of(new RefreshTokenRevocation(row.getRevokeReason(), row.getUpdatedAt()));
        });
    }
}
