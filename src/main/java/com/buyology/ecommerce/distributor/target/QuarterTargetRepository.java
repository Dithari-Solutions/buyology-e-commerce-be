package com.buyology.ecommerce.distributor.target;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface QuarterTargetRepository extends JpaRepository<QuarterTarget, UUID> {

    List<QuarterTarget> findByCompanyIdOrderByQuarterDesc(UUID companyId);

    Optional<QuarterTarget> findByCompanyIdAndQuarter(UUID companyId, String quarter);

    List<QuarterTarget> findAllByOrderByQuarterDesc();
}
