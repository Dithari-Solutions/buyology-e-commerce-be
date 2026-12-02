package com.buyology.ecommerce.distributor.packages;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface DistributorPackageRepository extends JpaRepository<DistributorPackage, UUID> {

    boolean existsByCodeIgnoreCase(String code);

    boolean existsByCodeIgnoreCaseAndIdNot(String code, UUID id);

    List<DistributorPackage> findAllByOrderByCreatedAtDesc();

    List<DistributorPackage> findByStatusOrderByCreatedAtDesc(DistributorPackage.Status status);

    List<DistributorPackage> findByIdIn(Collection<UUID> ids);
}
