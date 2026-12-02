package com.buyology.ecommerce.distributor.reseller;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorResellerRepository extends JpaRepository<DistributorReseller, UUID> {

    Optional<DistributorReseller> findByIdAndCompanyId(UUID id, UUID companyId);

    List<DistributorReseller> findByCompanyIdOrderByCompanyNameAsc(UUID companyId);

    List<DistributorReseller> findByIdIn(Collection<UUID> ids);

    long countByCompanyIdAndCreatedAtAfter(UUID companyId, Instant after);

    long countByCompanyIdAndStatus(UUID companyId, DistributorReseller.Status status);
}
