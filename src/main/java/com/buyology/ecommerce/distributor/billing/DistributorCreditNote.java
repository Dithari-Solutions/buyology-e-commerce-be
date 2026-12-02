package com.buyology.ecommerce.distributor.billing;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Credit on a distributor's account: a settled return, money received beyond what the invoices owed, or (once
 * the programme is merged) a rebate or an approved MDF claim. {@link #applied} grows as the note pays invoices;
 * what is left is account credit. The amount never changes once issued.
 */
@Entity
@Table(name = "distributor_credit_notes")
public class DistributorCreditNote {

    public enum Source {
        RETURN, OVERPAYMENT, REBATE, MDF;

        public String api() { return name().toLowerCase(); }
    }

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "number", nullable = false, length = 30, updatable = false)
    private String number;

    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, length = 20, updatable = false)
    private Source source;

    /** The record it pays ("RMA-…", "BT-…", "pi_…", "2026-Q3", "MDF-…"): one note per source record. */
    @Column(name = "source_ref", nullable = false, length = 80, updatable = false)
    private String sourceRef;

    @Column(name = "amount", nullable = false, precision = 14, scale = 2, updatable = false)
    private BigDecimal amount;

    @Column(name = "applied", nullable = false, precision = 14, scale = 2)
    private BigDecimal applied = BigDecimal.ZERO;

    @Column(name = "currency", nullable = false, length = 3, updatable = false)
    private String currency;

    @Column(name = "order_id", updatable = false)
    private UUID orderId;

    @Column(name = "return_id", updatable = false)
    private UUID returnId;

    @Column(name = "transfer_id", updatable = false)
    private UUID transferId;

    @Column(name = "payment_intent_id", updatable = false)
    private UUID paymentIntentId;

    @Column(name = "memo", length = 500)
    private String memo;

    @Column(name = "issued_at", nullable = false, updatable = false)
    private Instant issuedAt;

    @Column(name = "issued_by_user_id", updatable = false)
    private UUID issuedByUserId;

    @Column(name = "issued_by_name", nullable = false, length = 160, updatable = false)
    private String issuedByName;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
        if (applied == null) applied = BigDecimal.ZERO;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    /** What is left to apply: account credit. */
    public BigDecimal remaining() {
        BigDecimal left = (amount == null ? BigDecimal.ZERO : amount).subtract(applied == null ? BigDecimal.ZERO : applied);
        return left.signum() < 0 ? BigDecimal.ZERO.setScale(2) : left.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getNumber() { return number; }
    public void setNumber(String number) { this.number = number; }
    public UUID getCompanyId() { return companyId; }
    public void setCompanyId(UUID companyId) { this.companyId = companyId; }
    public Source getSource() { return source; }
    public void setSource(Source source) { this.source = source; }
    public String getSourceRef() { return sourceRef; }
    public void setSourceRef(String sourceRef) { this.sourceRef = sourceRef; }

    /**
     * The paid record as people read it. A rebate's reference is {@code <companyId>/2026-Q3}, because references
     * are unique across companies; this shows only the quarter.
     */
    public String displayRef() {
        if (source == Source.REBATE && sourceRef != null) {
            int slash = sourceRef.indexOf('/');
            if (slash > 0) return sourceRef.substring(slash + 1);
        }
        return sourceRef;
    }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public BigDecimal getApplied() { return applied; }
    public void setApplied(BigDecimal applied) { this.applied = applied; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public UUID getOrderId() { return orderId; }
    public void setOrderId(UUID orderId) { this.orderId = orderId; }
    public UUID getReturnId() { return returnId; }
    public void setReturnId(UUID returnId) { this.returnId = returnId; }
    public UUID getTransferId() { return transferId; }
    public void setTransferId(UUID transferId) { this.transferId = transferId; }
    public UUID getPaymentIntentId() { return paymentIntentId; }
    public void setPaymentIntentId(UUID paymentIntentId) { this.paymentIntentId = paymentIntentId; }
    public String getMemo() { return memo; }
    public void setMemo(String memo) { this.memo = memo; }
    public Instant getIssuedAt() { return issuedAt; }
    public void setIssuedAt(Instant issuedAt) { this.issuedAt = issuedAt; }
    public UUID getIssuedByUserId() { return issuedByUserId; }
    public void setIssuedByUserId(UUID issuedByUserId) { this.issuedByUserId = issuedByUserId; }
    public String getIssuedByName() { return issuedByName; }
    public void setIssuedByName(String issuedByName) { this.issuedByName = issuedByName; }
    public long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
