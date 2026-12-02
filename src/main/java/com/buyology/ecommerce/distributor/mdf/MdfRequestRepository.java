package com.buyology.ecommerce.distributor.mdf;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MdfRequestRepository extends JpaRepository<MdfRequest, UUID> {

    Optional<MdfRequest> findByNumber(String number);

    List<MdfRequest> findByCompanyIdOrderByCreatedAtDesc(UUID companyId);

    @Query("SELECT r FROM MdfRequest r WHERE r.status <> :draft AND (:companyId IS NULL OR r.companyId = :companyId) "
            + "AND (:status IS NULL OR r.status = :status) ORDER BY r.updatedAt DESC")
    List<MdfRequest> findForAdmin(@Param("draft") MdfRequest.Status draft, @Param("companyId") UUID companyId,
                                  @Param("status") MdfRequest.Status status);
}
