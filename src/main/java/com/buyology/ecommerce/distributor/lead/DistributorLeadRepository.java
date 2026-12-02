package com.buyology.ecommerce.distributor.lead;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorLeadRepository extends JpaRepository<DistributorLead, UUID> {

    Optional<DistributorLead> findByNumber(String number);

    List<DistributorLead> findByCompanyIdOrderByAssignedAtDesc(UUID companyId);

    List<DistributorLead> findByStatusAndRespondByBefore(DistributorLead.Status status, Instant before);

    long countByCompanyIdAndStatus(UUID companyId, DistributorLead.Status status);

    @Query("SELECT l FROM DistributorLead l WHERE (:companyId IS NULL OR l.companyId = :companyId) "
            + "AND (:status IS NULL OR l.status = :status) ORDER BY l.assignedAt DESC")
    List<DistributorLead> findForAdmin(@Param("companyId") UUID companyId, @Param("status") DistributorLead.Status status);
}
