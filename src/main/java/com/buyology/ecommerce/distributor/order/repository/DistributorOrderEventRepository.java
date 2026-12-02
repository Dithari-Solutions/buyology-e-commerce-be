package com.buyology.ecommerce.distributor.order.repository;

import com.buyology.ecommerce.distributor.order.domain.DistributorOrderEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface DistributorOrderEventRepository extends JpaRepository<DistributorOrderEvent, UUID> {

    List<DistributorOrderEvent> findByOrderIdOrderByAtAsc(UUID orderId);

    List<DistributorOrderEvent> findByOrderIdInOrderByAtAsc(Collection<UUID> orderIds);
}
