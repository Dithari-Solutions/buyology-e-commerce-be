package com.buyology.ecommerce.distributor.notification;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorNotificationRepository extends JpaRepository<DistributorNotification, UUID> {

    Optional<DistributorNotification> findByIdAndMemberId(UUID id, UUID memberId);

    /** A member's feed, newest first; {@code unreadOnly} keeps unread ones; {@code before} pages back in time. */
    @Query("SELECT n FROM DistributorNotification n WHERE n.memberId = :memberId "
            + "AND (:unreadOnly = false OR n.readAt IS NULL) AND n.createdAt < :before ORDER BY n.createdAt DESC")
    List<DistributorNotification> feed(@Param("memberId") UUID memberId, @Param("unreadOnly") boolean unreadOnly,
                                       @Param("before") Instant before, Pageable pageable);

    long countByMemberIdAndReadAtIsNull(UUID memberId);

    @Modifying
    @Query("UPDATE DistributorNotification n SET n.readAt = :now WHERE n.memberId = :memberId AND n.readAt IS NULL")
    int markAllRead(@Param("memberId") UUID memberId, @Param("now") Instant now);

    @Modifying
    @Query("DELETE FROM DistributorNotification n WHERE n.createdAt < :cutoff")
    int deleteOlderThan(@Param("cutoff") Instant cutoff);
}
