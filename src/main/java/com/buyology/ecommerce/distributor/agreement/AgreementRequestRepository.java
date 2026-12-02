package com.buyology.ecommerce.distributor.agreement;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AgreementRequestRepository extends JpaRepository<AgreementRequest, UUID> {

    List<AgreementRequest> findByAgreementIdOrderByRequestedAtDesc(UUID agreementId);
}
