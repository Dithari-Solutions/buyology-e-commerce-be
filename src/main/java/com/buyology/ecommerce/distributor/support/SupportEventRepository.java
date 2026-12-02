package com.buyology.ecommerce.distributor.support;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface SupportEventRepository extends JpaRepository<SupportEvent, UUID> {

    List<SupportEvent> findByTicketIdInOrderByOccurredAtAsc(Collection<UUID> ticketIds);
}
