package com.buyology.ecommerce.distributor.payment.repository;

import com.buyology.ecommerce.distributor.payment.domain.DistributorBankTransfer;
import com.buyology.ecommerce.distributor.payment.domain.DistributorBankTransferAllocation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface DistributorBankTransferAllocationRepository extends JpaRepository<DistributorBankTransferAllocation, UUID> {

    List<DistributorBankTransferAllocation> findByTransferId(UUID transferId);

    List<DistributorBankTransferAllocation> findByTransferIdIn(Collection<UUID> transferIds);

    /** Invoices already covered by a transfer still waiting for review. */
    @Query("SELECT a.invoiceId FROM DistributorBankTransferAllocation a, DistributorBankTransfer t "
            + "WHERE t.id = a.transferId AND t.status IN :statuses AND a.invoiceId IN :invoiceIds")
    List<UUID> invoicesInOpenTransfers(@Param("invoiceIds") Collection<UUID> invoiceIds,
                                       @Param("statuses") Collection<DistributorBankTransfer.Status> statuses);
}
