package com.buyology.ecommerce.distributor.sellout;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SellOutReportRepository extends JpaRepository<SellOutReport, UUID> {

    Optional<SellOutReport> findByCompanyIdAndPeriod(UUID companyId, String period);

    List<SellOutReport> findByCompanyIdOrderByPeriodDesc(UUID companyId);

    List<SellOutReport> findByCompanyIdAndStatusInOrderByPeriodAsc(UUID companyId, Collection<SellOutReport.Status> statuses);

    @Query("SELECT r FROM SellOutReport r WHERE (:companyId IS NULL OR r.companyId = :companyId) "
            + "AND (:status IS NULL OR r.status = :status) AND (:period IS NULL OR r.period = :period) "
            + "ORDER BY r.period DESC, r.updatedAt DESC")
    List<SellOutReport> findForAdmin(@Param("companyId") UUID companyId, @Param("status") SellOutReport.Status status,
                                     @Param("period") String period);
}
