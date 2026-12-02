package com.buyology.ecommerce.distributor.compliance;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ComplianceDocumentRepository extends JpaRepository<ComplianceDocument, UUID> {

    List<ComplianceDocument> findByCompanyId(UUID companyId);

    Optional<ComplianceDocument> findByCompanyIdAndKind(UUID companyId, ComplianceDocument.Kind kind);

    List<ComplianceDocument> findAllByOrderByUpdatedAtDesc();

    List<ComplianceDocument> findByStatus(ComplianceDocument.Status status);
}
