package com.buyology.ecommerce.distributor.compliance;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface ComplianceDocumentEventRepository extends JpaRepository<ComplianceDocumentEvent, UUID> {

    List<ComplianceDocumentEvent> findByDocumentIdInOrderByOccurredAtAsc(Collection<UUID> documentIds);
}
