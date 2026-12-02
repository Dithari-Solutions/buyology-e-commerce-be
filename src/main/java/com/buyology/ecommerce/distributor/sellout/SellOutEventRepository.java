package com.buyology.ecommerce.distributor.sellout;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface SellOutEventRepository extends JpaRepository<SellOutEvent, UUID> {

    List<SellOutEvent> findByReportIdInOrderByOccurredAtAsc(Collection<UUID> reportIds);
}
