package com.buyology.ecommerce.distributor.notification;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface DistributorNotificationPrefRepository extends JpaRepository<DistributorNotificationPref, UUID> {

    List<DistributorNotificationPref> findByMemberId(UUID memberId);

    List<DistributorNotificationPref> findByEventAndMemberIdIn(String event, Collection<UUID> memberIds);
}
