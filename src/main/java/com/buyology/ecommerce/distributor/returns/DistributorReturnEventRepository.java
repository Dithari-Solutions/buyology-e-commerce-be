package com.buyology.ecommerce.distributor.returns;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface DistributorReturnEventRepository extends JpaRepository<DistributorReturnEvent, UUID> {

    List<DistributorReturnEvent> findByReturnIdInOrderByOccurredAtAsc(Collection<UUID> returnIds);
}
