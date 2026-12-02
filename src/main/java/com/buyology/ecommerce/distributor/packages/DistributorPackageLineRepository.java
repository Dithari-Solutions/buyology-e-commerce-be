package com.buyology.ecommerce.distributor.packages;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface DistributorPackageLineRepository extends JpaRepository<DistributorPackageLine, UUID> {

    List<DistributorPackageLine> findByPackageIdOrderByPositionAsc(UUID packageId);

    List<DistributorPackageLine> findByPackageIdInOrderByPositionAsc(Collection<UUID> packageIds);

    @Modifying
    @Query("DELETE FROM DistributorPackageLine l WHERE l.packageId = :packageId")
    int deleteByPackage(@Param("packageId") UUID packageId);
}
