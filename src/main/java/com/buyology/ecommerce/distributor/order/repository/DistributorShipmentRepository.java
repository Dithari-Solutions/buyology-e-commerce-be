package com.buyology.ecommerce.distributor.order.repository;

import com.buyology.ecommerce.distributor.order.domain.DistributorShipment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface DistributorShipmentRepository extends JpaRepository<DistributorShipment, UUID> {

    List<DistributorShipment> findByOrderIdOrderByShippedAtAsc(UUID orderId);

    List<DistributorShipment> findByOrderIdInOrderByShippedAtAsc(Collection<UUID> orderIds);
}
