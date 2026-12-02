package com.buyology.ecommerce.distributor.quote;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface DistributorQuoteItemRepository extends JpaRepository<DistributorQuoteItem, UUID> {

    List<DistributorQuoteItem> findByQuoteIdInOrderByPositionAsc(Collection<UUID> quoteIds);
}
