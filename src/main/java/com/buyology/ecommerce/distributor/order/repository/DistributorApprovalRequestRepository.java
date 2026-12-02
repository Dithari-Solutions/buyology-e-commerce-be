package com.buyology.ecommerce.distributor.order.repository;

import com.buyology.ecommerce.distributor.order.domain.ApprovalStatus;
import com.buyology.ecommerce.distributor.order.domain.DistributorApprovalRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorApprovalRequestRepository extends JpaRepository<DistributorApprovalRequest, UUID> {

    Optional<DistributorApprovalRequest> findByIdAndCompanyId(UUID id, UUID companyId);

    Optional<DistributorApprovalRequest> findByNumberAndCompanyId(String number, UUID companyId);

    List<DistributorApprovalRequest> findByCompanyIdOrderByCreatedAtDesc(UUID companyId, Pageable pageable);

    @Query("SELECT a FROM DistributorApprovalRequest a WHERE (:companyId IS NULL OR a.companyId = :companyId) "
            + "AND (:status IS NULL OR a.status = :status) ORDER BY a.createdAt DESC")
    List<DistributorApprovalRequest> findForAdmin(@Param("companyId") UUID companyId,
                                                  @Param("status") ApprovalStatus status, Pageable pageable);
}
