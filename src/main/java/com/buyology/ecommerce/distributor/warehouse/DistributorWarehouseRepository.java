package com.buyology.ecommerce.distributor.warehouse;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorWarehouseRepository extends JpaRepository<DistributorWarehouse, UUID> {

    List<DistributorWarehouse> findByCompanyIdAndDeletedAtIsNullOrderByCreatedAtAsc(UUID companyId);

    Optional<DistributorWarehouse> findByIdAndCompanyIdAndDeletedAtIsNull(UUID id, UUID companyId);

    boolean existsByCompanyIdAndCodeIgnoreCaseAndDeletedAtIsNull(UUID companyId, String code);

    boolean existsByCompanyIdAndCodeIgnoreCaseAndDeletedAtIsNullAndIdNot(UUID companyId, String code, UUID id);
}
