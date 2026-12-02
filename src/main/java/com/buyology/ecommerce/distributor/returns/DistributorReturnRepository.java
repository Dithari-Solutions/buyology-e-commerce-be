package com.buyology.ecommerce.distributor.returns;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorReturnRepository extends JpaRepository<DistributorReturn, UUID> {

    Optional<DistributorReturn> findByIdAndCompanyId(UUID id, UUID companyId);

    Optional<DistributorReturn> findByNumberAndCompanyId(String number, UUID companyId);

    Optional<DistributorReturn> findByNumber(String number);

    List<DistributorReturn> findByCompanyIdOrderByCreatedAtDesc(UUID companyId);

    List<DistributorReturn> findByOrderId(UUID orderId);

    @Query("SELECT r FROM DistributorReturn r WHERE (:companyId IS NULL OR r.companyId = :companyId) ORDER BY r.createdAt DESC")
    List<DistributorReturn> findForAdmin(@Param("companyId") UUID companyId, Pageable pageable);
}
