package com.buyology.ecommerce.distributor.target;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RebatePayoutRepository extends JpaRepository<RebatePayout, UUID> {

    List<RebatePayout> findByCompanyId(UUID companyId);

    Optional<RebatePayout> findByCompanyIdAndQuarter(UUID companyId, String quarter);

    boolean existsByCompanyIdAndQuarter(UUID companyId, String quarter);
}
