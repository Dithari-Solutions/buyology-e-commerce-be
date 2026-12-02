package com.buyology.ecommerce.distributor.order.repository;

import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderUnit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface DistributorOrderUnitRepository extends JpaRepository<DistributorOrderUnit, UUID> {

    List<DistributorOrderUnit> findByOrderIdOrderByItemCodeAsc(UUID orderId);

    /**
     * Units held by open distributor orders, per item code: the part of the ERPNext stock that is
     * already promised. Returns {@code [itemCode, sum(units)]} rows.
     */
    @Query("SELECT u.itemCode, SUM(u.units) FROM DistributorOrderUnit u, DistributorOrder o "
            + "WHERE o.id = u.orderId AND o.status IN :statuses AND u.itemCode IN :codes GROUP BY u.itemCode")
    List<Object[]> reservedUnits(@Param("codes") Collection<String> codes,
                                 @Param("statuses") Collection<DistributorOrderStatus> statuses);
}
