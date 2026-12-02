package com.buyology.ecommerce.distributor.order.domain;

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
 * A buyer's checkout above their approval limit, waiting for an Owner or Finance decision. Nothing is
 * reserved or charged until it is approved; approval re-prices and re-checks it, then places the order.
 */
@Entity
@Table(name = "distributor_approval_requests")
public class DistributorApprovalRequest {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "number", nullable = false, length = 30, updatable = false)
    private String number;

    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;

    @Column(name = "requested_by_member_id", nullable = false)
    private UUID requestedByMemberId;

    @Column(name = "requested_by_name", nullable = false, length = 160)
    private String requestedByName;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private ApprovalStatus status = ApprovalStatus.PENDING;

    /** The requester's limit when they asked. */
    @Column(name = "approval_limit", nullable = false, precision = 14, scale = 2)
    private BigDecimal approvalLimit;

    /** The checkout input as sent (JSON), replayed on approval. */
    @Column(name = "draft_json", nullable = false, columnDefinition = "TEXT")
    private String draftJson;

    /** The priced lines and totals at request time (JSON), what the approver is shown. */
    @Column(name = "quote_json", nullable = false, columnDefinition = "TEXT")
    private String quoteJson;

    @Column(name = "total", nullable = false, precision = 14, scale = 2)
    private BigDecimal total;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decided_by_member_id")
    private UUID decidedByMemberId;

    @Column(name = "decided_by_name", length = 160)
    private String decidedByName;

    @Column(name = "rejection_reason", length = 500)
    private String rejectionReason;

    @Column(name = "order_id")
    private UUID orderId;

    @Version
    @Column(name = "version", nullable = false)
    private Long version = 0L;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
        if (status == null) status = ApprovalStatus.PENDING;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getNumber() { return number; }
    public void setNumber(String number) { this.number = number; }
    public UUID getCompanyId() { return companyId; }
    public void setCompanyId(UUID companyId) { this.companyId = companyId; }
    public UUID getRequestedByMemberId() { return requestedByMemberId; }
    public void setRequestedByMemberId(UUID requestedByMemberId) { this.requestedByMemberId = requestedByMemberId; }
    public String getRequestedByName() { return requestedByName; }
    public void setRequestedByName(String requestedByName) { this.requestedByName = requestedByName; }
    public ApprovalStatus getStatus() { return status; }
    public void setStatus(ApprovalStatus status) { this.status = status; }
    public BigDecimal getApprovalLimit() { return approvalLimit; }
    public void setApprovalLimit(BigDecimal approvalLimit) { this.approvalLimit = approvalLimit; }
    public String getDraftJson() { return draftJson; }
    public void setDraftJson(String draftJson) { this.draftJson = draftJson; }
    public String getQuoteJson() { return quoteJson; }
    public void setQuoteJson(String quoteJson) { this.quoteJson = quoteJson; }
    public BigDecimal getTotal() { return total; }
    public void setTotal(BigDecimal total) { this.total = total; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public Instant getDecidedAt() { return decidedAt; }
    public void setDecidedAt(Instant decidedAt) { this.decidedAt = decidedAt; }
    public UUID getDecidedByMemberId() { return decidedByMemberId; }
    public void setDecidedByMemberId(UUID decidedByMemberId) { this.decidedByMemberId = decidedByMemberId; }
    public String getDecidedByName() { return decidedByName; }
    public void setDecidedByName(String decidedByName) { this.decidedByName = decidedByName; }
    public String getRejectionReason() { return rejectionReason; }
    public void setRejectionReason(String rejectionReason) { this.rejectionReason = rejectionReason; }
    public UUID getOrderId() { return orderId; }
    public void setOrderId(UUID orderId) { this.orderId = orderId; }
    public Long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
