package com.buyology.ecommerce.distributor.reseller;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ResellerEventRepository extends JpaRepository<ResellerEvent, UUID> {

    List<ResellerEvent> findByResellerIdOrderByOccurredAtDesc(UUID resellerId);
}
