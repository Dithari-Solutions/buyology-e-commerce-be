package com.buyology.ecommerce.distributor.company.repository;

import com.buyology.ecommerce.distributor.company.domain.DistributorInviteToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface DistributorInviteTokenRepository extends JpaRepository<DistributorInviteToken, UUID> {

    Optional<DistributorInviteToken> findByTokenHash(String tokenHash);

    /** Ends every open link of a member, so only the newest invite works. */
    @Modifying
    @Query("UPDATE DistributorInviteToken t SET t.usedAt = :now WHERE t.memberId = :memberId AND t.usedAt IS NULL")
    int closeOpenTokens(@Param("memberId") UUID memberId, @Param("now") Instant now);
}
