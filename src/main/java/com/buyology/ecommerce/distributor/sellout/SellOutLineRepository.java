package com.buyology.ecommerce.distributor.sellout;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface SellOutLineRepository extends JpaRepository<SellOutReportLine, UUID> {

    List<SellOutReportLine> findByReportIdOrderByPositionAsc(UUID reportId);

    List<SellOutReportLine> findByReportIdInOrderByPositionAsc(Collection<UUID> reportIds);

    boolean existsByResellerId(UUID resellerId);

    @Modifying
    @Query("DELETE FROM SellOutReportLine l WHERE l.reportId = :reportId")
    int deleteByReport(@Param("reportId") UUID reportId);
}
