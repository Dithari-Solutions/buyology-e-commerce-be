package com.buyology.ecommerce.distributor.company.repository;

import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface DistributorCompanyRepository extends JpaRepository<DistributorCompany, UUID> {

    boolean existsByNameIgnoreCase(String name);

    List<DistributorCompany> findAllByOrderByNameAsc();

    List<DistributorCompany> findByCountryId(UUID countryId);

    /** The companies whose region store is one of these (retail order alerts, checkpoint 2). */
    List<DistributorCompany> findByStoreIdIn(java.util.Collection<UUID> storeIds);
}
