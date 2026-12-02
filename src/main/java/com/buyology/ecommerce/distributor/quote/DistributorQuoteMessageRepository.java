package com.buyology.ecommerce.distributor.quote;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface DistributorQuoteMessageRepository extends JpaRepository<DistributorQuoteMessage, UUID> {

    List<DistributorQuoteMessage> findByQuoteIdInOrderByCreatedAtAsc(Collection<UUID> quoteIds);
}
