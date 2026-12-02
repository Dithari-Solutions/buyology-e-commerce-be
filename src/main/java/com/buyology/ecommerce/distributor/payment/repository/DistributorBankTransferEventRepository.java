package com.buyology.ecommerce.distributor.payment.repository;

import com.buyology.ecommerce.distributor.payment.domain.DistributorBankTransferEvent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface DistributorBankTransferEventRepository extends JpaRepository<DistributorBankTransferEvent, UUID> {

    List<DistributorBankTransferEvent> findByTransferIdOrderByOccurredAtAsc(UUID transferId);

    List<DistributorBankTransferEvent> findByTransferIdInOrderByOccurredAtAsc(Collection<UUID> transferIds);
}
