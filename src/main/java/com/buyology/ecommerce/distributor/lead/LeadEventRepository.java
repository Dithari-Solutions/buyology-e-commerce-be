package com.buyology.ecommerce.distributor.lead;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface LeadEventRepository extends JpaRepository<LeadEvent, UUID> {

    List<LeadEvent> findByLeadIdOrderByOccurredAtAsc(UUID leadId);

    List<LeadEvent> findByLeadIdInOrderByOccurredAtAsc(Collection<UUID> leadIds);
}
