package com.buyology.ecommerce.distributor.agreement;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AgreementRepository extends JpaRepository<DistributorAgreement, UUID> {

    Optional<DistributorAgreement> findByCompanyId(UUID companyId);

    Optional<DistributorAgreement> findByNumberIgnoreCase(String number);

    List<DistributorAgreement> findAllByOrderByUpdatedAtDesc();
}
