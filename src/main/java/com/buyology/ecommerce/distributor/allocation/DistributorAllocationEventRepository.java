package com.buyology.ecommerce.distributor.allocation;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface DistributorAllocationEventRepository extends JpaRepository<DistributorAllocationEvent, UUID> {

    List<DistributorAllocationEvent> findByAllocationIdInOrderByOccurredAtAsc(Collection<UUID> allocationIds);
}
