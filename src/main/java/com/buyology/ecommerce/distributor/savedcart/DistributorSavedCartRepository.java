package com.buyology.ecommerce.distributor.savedcart;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorSavedCartRepository extends JpaRepository<DistributorSavedCart, UUID> {

    List<DistributorSavedCart> findByMemberIdOrderByUpdatedAtDesc(UUID memberId);

    Optional<DistributorSavedCart> findByIdAndMemberId(UUID id, UUID memberId);

    long countByMemberId(UUID memberId);
}
