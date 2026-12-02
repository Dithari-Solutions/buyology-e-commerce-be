package com.buyology.ecommerce.distributor.mdf;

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
import java.time.LocalDate;
import java.util.Locale;
import java.util.UUID;

/**
 * A marketing development fund request and, after the activity, its claim. draft → submitted → pre_approved |
 * declined; pre_approved → claim_submitted → claim_approved (paid as a credit note) | claim_rejected.
 */
@Entity
@Table(name = "distributor_mdf_requests")
public class MdfRequest {

    public enum ActivityType { EVENT, DIGITAL_ADS, POS_MATERIAL, TRAINING, OTHER }

    public enum Status {
        DRAFT, SUBMITTED, PRE_APPROVED, DECLINED, CLAIM_SUBMITTED, CLAIM_APPROVED, CLAIM_REJECTED;

        public String api() { return name().toLowerCase(Locale.ROOT); }
    }

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "number", nullable = false, length = 30, updatable = false)
    private String number;

    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;

    @Column(name = "fund_year", nullable = false)
    private Integer fundYear;

    @Column(name = "created_by_member_id", nullable = false, updatable = false)
    private UUID createdByMemberId;

    @Column(name = "created_by_name", nullable = false, length = 160, updatable = false)
    private String createdByName;

    @Enumerated(EnumType.STRING)
    @Column(name = "activity_type", nullable = false, length = 20)
    private ActivityType activityType;

    @Column(name = "title", nullable = false, length = 100)
    private String title;

    @Column(name = "planned_date", nullable = false)
    private LocalDate plannedDate;

    @Column(name = "amount", nullable = false, precision = 14, scale = 2)
    private BigDecimal amount;

    @Column(name = "description", nullable = false, length = 2000)
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status;

    @Column(name = "approved_amount", precision = 14, scale = 2)
    private BigDecimal approvedAmount;

    @Column(name = "decision_comment", length = 1000)
    private String decisionComment;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "claim_submitted_at")
    private Instant claimSubmittedAt;

    @Column(name = "claim_submitted_by", length = 160)
    private String claimSubmittedBy;

    @Column(name = "claim_actual_amount", precision = 14, scale = 2)
    private BigDecimal claimActualAmount;

    @Column(name = "claim_results", length = 2000)
    private String claimResults;

    @Column(name = "claim_decided_at")
    private Instant claimDecidedAt;

    @Column(name = "claim_rejection_reason", length = 1000)
    private String claimRejectionReason;

    @Column(name = "credit_note_number", length = 30)
    private String creditNoteNumber;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) createdAt = now;
        updatedAt = now;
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
    public int getFundYear() { return fundYear == null ? 0 : fundYear; }
    public void setFundYear(int fundYear) { this.fundYear = fundYear; }
    public UUID getCreatedByMemberId() { return createdByMemberId; }
    public void setCreatedByMemberId(UUID createdByMemberId) { this.createdByMemberId = createdByMemberId; }
    public String getCreatedByName() { return createdByName; }
    public void setCreatedByName(String createdByName) { this.createdByName = createdByName; }
    public ActivityType getActivityType() { return activityType; }
    public void setActivityType(ActivityType activityType) { this.activityType = activityType; }
    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }
    public LocalDate getPlannedDate() { return plannedDate; }
    public void setPlannedDate(LocalDate plannedDate) { this.plannedDate = plannedDate; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public BigDecimal getApprovedAmount() { return approvedAmount; }
    public void setApprovedAmount(BigDecimal approvedAmount) { this.approvedAmount = approvedAmount; }
    public String getDecisionComment() { return decisionComment; }
    public void setDecisionComment(String decisionComment) { this.decisionComment = decisionComment; }
    public Instant getDecidedAt() { return decidedAt; }
    public void setDecidedAt(Instant decidedAt) { this.decidedAt = decidedAt; }
    public Instant getClaimSubmittedAt() { return claimSubmittedAt; }
    public void setClaimSubmittedAt(Instant claimSubmittedAt) { this.claimSubmittedAt = claimSubmittedAt; }
    public String getClaimSubmittedBy() { return claimSubmittedBy; }
    public void setClaimSubmittedBy(String claimSubmittedBy) { this.claimSubmittedBy = claimSubmittedBy; }
    public BigDecimal getClaimActualAmount() { return claimActualAmount; }
    public void setClaimActualAmount(BigDecimal claimActualAmount) { this.claimActualAmount = claimActualAmount; }
    public String getClaimResults() { return claimResults; }
    public void setClaimResults(String claimResults) { this.claimResults = claimResults; }
    public Instant getClaimDecidedAt() { return claimDecidedAt; }
    public void setClaimDecidedAt(Instant claimDecidedAt) { this.claimDecidedAt = claimDecidedAt; }
    public String getClaimRejectionReason() { return claimRejectionReason; }
    public void setClaimRejectionReason(String claimRejectionReason) { this.claimRejectionReason = claimRejectionReason; }
    public String getCreditNoteNumber() { return creditNoteNumber; }
    public void setCreditNoteNumber(String creditNoteNumber) { this.creditNoteNumber = creditNoteNumber; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
