package com.buyology.ecommerce.distributor.payment.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.util.UUID;

/** One invoice a transfer settles: what it owed at submission, and on approval what was applied. */
@Entity
@Table(name = "distributor_bank_transfer_allocations")
public class DistributorBankTransferAllocation {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "transfer_id", nullable = false)
    private UUID transferId;

    @Column(name = "invoice_id", nullable = false)
    private UUID invoiceId;

    @Column(name = "amount_due", nullable = false, precision = 14, scale = 2)
    private BigDecimal amountDue;

    @Column(name = "applied", precision = 14, scale = 2)
    private BigDecimal applied;

    @Column(name = "balance_after", precision = 14, scale = 2)
    private BigDecimal balanceAfter;

    public DistributorBankTransferAllocation() {
    }

    public DistributorBankTransferAllocation(UUID transferId, UUID invoiceId, BigDecimal amountDue) {
        this.transferId = transferId;
        this.invoiceId = invoiceId;
        this.amountDue = amountDue;
    }

    public UUID getId() { return id; }
    public UUID getTransferId() { return transferId; }
    public void setTransferId(UUID transferId) { this.transferId = transferId; }
    public UUID getInvoiceId() { return invoiceId; }
    public void setInvoiceId(UUID invoiceId) { this.invoiceId = invoiceId; }
    public BigDecimal getAmountDue() { return amountDue; }
    public void setAmountDue(BigDecimal amountDue) { this.amountDue = amountDue; }
    public BigDecimal getApplied() { return applied; }
    public void setApplied(BigDecimal applied) { this.applied = applied; }
    public BigDecimal getBalanceAfter() { return balanceAfter; }
    public void setBalanceAfter(BigDecimal balanceAfter) { this.balanceAfter = balanceAfter; }
}
