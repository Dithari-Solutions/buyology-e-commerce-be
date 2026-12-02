package com.buyology.ecommerce.distributor.order.repository;

import com.buyology.ecommerce.distributor.order.domain.DistributorOrderLine;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface DistributorOrderLineRepository extends JpaRepository<DistributorOrderLine, UUID> {

    List<DistributorOrderLine> findByOrderIdOrderByPositionAsc(UUID orderId);

    List<DistributorOrderLine> findByOrderIdInOrderByPositionAsc(Collection<UUID> orderIds);

    /** Packages a company already bought, per package, in orders that were not cancelled. */
    @Query("SELECT l.packageId, SUM(l.quantity) FROM DistributorOrderLine l, DistributorOrder o "
            + "WHERE o.id = l.orderId AND o.companyId = :companyId AND o.status <> :cancelled "
            + "AND l.packageId IN :packageIds GROUP BY l.packageId")
    List<Object[]> packagesOrderedByCompany(@Param("companyId") UUID companyId,
                                            @Param("packageIds") Collection<UUID> packageIds,
                                            @Param("cancelled") DistributorOrderStatus cancelled);

    /** Packages bought by every distributor together, for the admin view. */
    @Query("SELECT l.packageId, SUM(l.quantity) FROM DistributorOrderLine l, DistributorOrder o "
            + "WHERE o.id = l.orderId AND o.status <> :cancelled AND l.packageId IN :packageIds GROUP BY l.packageId")
    List<Object[]> packagesOrdered(@Param("packageIds") Collection<UUID> packageIds,
                                   @Param("cancelled") DistributorOrderStatus cancelled);

    boolean existsByPackageId(UUID packageId);
}
