package com.buyology.ecommerce.distributor.reseller;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ResellerPriceLevelRepository extends JpaRepository<ResellerPriceLevel, UUID> {

    List<ResellerPriceLevel> findByCompanyId(UUID companyId);
}
