package com.buyology.ecommerce.distributor.agreement;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AgreementAmendmentRepository extends JpaRepository<AgreementAmendment, UUID> {

    List<AgreementAmendment> findByAgreementIdOrderByEffectiveDateDescCodeDesc(UUID agreementId);

    Optional<AgreementAmendment> findByAgreementIdAndCode(UUID agreementId, String code);

    List<AgreementAmendment> findByAgreementId(UUID agreementId);
}
