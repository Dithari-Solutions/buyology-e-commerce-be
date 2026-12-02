package com.buyology.ecommerce.distributor.compliance;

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

import java.time.Instant;
import java.time.LocalDate;
import java.util.Locale;
import java.util.UUID;

/**
 * A compliance document of one kind for one company, once something was uploaded (no row = "missing"). The
 * approved copy stays on file as {@code previous*} while a replacement is reviewed.
 */
@Entity
@Table(name = "distributor_compliance_documents")
public class ComplianceDocument {

    public enum Kind {
        TRADE_LICENCE("trade licence"), VAT_CERTIFICATE("VAT/TRN certificate"), INSURANCE_CERTIFICATE("insurance certificate"),
        SIGNATORY_ID("authorised signatory ID"), BANK_LETTER("bank confirmation letter"), CODE_OF_CONDUCT("signed code of conduct");

        private final String label;

        Kind(String label) { this.label = label; }

        public String label() { return label; }

        public String api() { return name().toLowerCase(Locale.ROOT); }

        public static Kind fromApi(String value) {
            if (value == null || value.isBlank()) return null;
            try {
                return valueOf(value.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    public enum Status {
        UNDER_REVIEW, APPROVED, REJECTED;

        public String api() { return name().toLowerCase(Locale.ROOT); }
    }

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 30, updatable = false)
    private Kind kind;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status;

    @Column(name = "file_id", nullable = false)
    private UUID fileId;

    @Column(name = "expires_on", nullable = false)
    private LocalDate expiresOn;

    @Column(name = "uploaded_at", nullable = false)
    private Instant uploadedAt;

    @Column(name = "uploaded_by", nullable = false, length = 160)
    private String uploadedBy;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Column(name = "reviewed_by_user_id")
    private UUID reviewedByUserId;

    @Column(name = "reason", length = 1000)
    private String reason;

    @Column(name = "previous_file_id")
    private UUID previousFileId;

    @Column(name = "previous_expires_on")
    private LocalDate previousExpiresOn;

    @Column(name = "previous_approved_at")
    private Instant previousApprovedAt;

    @Column(name = "reminded_for", length = 40)
    private String remindedFor;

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
    public UUID getCompanyId() { return companyId; }
    public void setCompanyId(UUID companyId) { this.companyId = companyId; }
    public Kind getKind() { return kind; }
    public void setKind(Kind kind) { this.kind = kind; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public UUID getFileId() { return fileId; }
    public void setFileId(UUID fileId) { this.fileId = fileId; }
    public LocalDate getExpiresOn() { return expiresOn; }
    public void setExpiresOn(LocalDate expiresOn) { this.expiresOn = expiresOn; }
    public Instant getUploadedAt() { return uploadedAt; }
    public void setUploadedAt(Instant uploadedAt) { this.uploadedAt = uploadedAt; }
    public String getUploadedBy() { return uploadedBy; }
    public void setUploadedBy(String uploadedBy) { this.uploadedBy = uploadedBy; }
    public Instant getReviewedAt() { return reviewedAt; }
    public void setReviewedAt(Instant reviewedAt) { this.reviewedAt = reviewedAt; }
    public UUID getReviewedByUserId() { return reviewedByUserId; }
    public void setReviewedByUserId(UUID reviewedByUserId) { this.reviewedByUserId = reviewedByUserId; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public UUID getPreviousFileId() { return previousFileId; }
    public void setPreviousFileId(UUID previousFileId) { this.previousFileId = previousFileId; }
    public LocalDate getPreviousExpiresOn() { return previousExpiresOn; }
    public void setPreviousExpiresOn(LocalDate previousExpiresOn) { this.previousExpiresOn = previousExpiresOn; }
    public Instant getPreviousApprovedAt() { return previousApprovedAt; }
    public void setPreviousApprovedAt(Instant previousApprovedAt) { this.previousApprovedAt = previousApprovedAt; }
    public String getRemindedFor() { return remindedFor; }
    public void setRemindedFor(String remindedFor) { this.remindedFor = remindedFor; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
