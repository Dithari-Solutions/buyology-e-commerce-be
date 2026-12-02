package com.buyology.ecommerce.distributor.order.repository;

import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import com.buyology.ecommerce.distributor.order.domain.DistributorPaymentMethod;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorOrderRepository extends JpaRepository<DistributorOrder, UUID> {

    Optional<DistributorOrder> findByNumber(String number);

    Optional<DistributorOrder> findByIdAndCompanyId(UUID id, UUID companyId);

    Optional<DistributorOrder> findByNumberAndCompanyId(String number, UUID companyId);

    List<DistributorOrder> findByCompanyIdOrderByCreatedAtDesc(UUID companyId, Pageable pageable);

    List<DistributorOrder> findByCompanyIdAndStatusOrderByCreatedAtDesc(UUID companyId, DistributorOrderStatus status,
                                                                         Pageable pageable);

    List<DistributorOrder> findByIdIn(Collection<UUID> ids);

    boolean existsByShipToWarehouseIdAndStatusIn(UUID warehouseId, Collection<DistributorOrderStatus> statuses);

    List<DistributorOrder> findByPaymentMethodAndStatusAndCreatedAtBefore(DistributorPaymentMethod method,
                                                                           DistributorOrderStatus status,
                                                                           Instant before);

    @Query("SELECT o FROM DistributorOrder o WHERE (:status IS NULL OR o.status = :status) "
            + "AND (:companyId IS NULL OR o.companyId = :companyId) ORDER BY o.createdAt DESC")
    Page<DistributorOrder> findForAdmin(@Param("status") DistributorOrderStatus status,
                                        @Param("companyId") UUID companyId, Pageable pageable);

    @Query("SELECT o FROM DistributorOrder o WHERE (:status IS NULL OR o.status = :status) "
            + "AND (:companyId IS NULL OR o.companyId = :companyId) "
            + "AND (LOWER(o.number) LIKE :pattern OR LOWER(o.purchaseOrder) LIKE :pattern "
            + "OR LOWER(o.customerCompanyName) LIKE :pattern) ORDER BY o.createdAt DESC")
    Page<DistributorOrder> searchForAdmin(@Param("status") DistributorOrderStatus status,
                                          @Param("companyId") UUID companyId,
                                          @Param("pattern") String pattern, Pageable pageable);
}
