package com.buyology.ecommerce.distributor.programme.files;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

/**
 * A file attached to a programme record: an MDF claim proof, a compliance document, a support attachment, the
 * signed agreement or an amendment, or a sell-out CSV. The bytes are private under
 * {@code distributor-programme/<companyId>/<purpose>/}; the type is the one the bytes showed; the record it was
 * attached to (once) is {@link #ownerType}/{@link #ownerId}.
 */
@Entity
@Table(name = "distributor_programme_files")
public class ProgrammeFile {

    public enum Purpose {
        MDF_PROOF, COMPLIANCE_DOCUMENT, SUPPORT_ATTACHMENT, SELL_OUT_CSV, AGREEMENT;

        public String api() { return name().toLowerCase(Locale.ROOT); }

        public static Purpose fromApi(String value) {
            if (value == null || value.isBlank()) return null;
            try {
                return valueOf(value.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    /** The kinds of record a file can belong to. */
    public static final String OWNER_MDF_CLAIM = "MDF_CLAIM";
    public static final String OWNER_COMPLIANCE_DOCUMENT = "COMPLIANCE_DOCUMENT";
    public static final String OWNER_SUPPORT_MESSAGE = "SUPPORT_MESSAGE";
    public static final String OWNER_SELL_OUT_REPORT = "SELL_OUT_REPORT";
    public static final String OWNER_AGREEMENT = "AGREEMENT";
    public static final String OWNER_AMENDMENT = "AGREEMENT_AMENDMENT";

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;

    @Enumerated(EnumType.STRING)
    @Column(name = "purpose", nullable = false, length = 30)
    private Purpose purpose;

    @Column(name = "object_key", nullable = false, length = 512)
    private String objectKey;

    @Column(name = "file_name", nullable = false, length = 200)
    private String fileName;

    @Column(name = "content_type", nullable = false, length = 40)
    private String contentType;

    @Column(name = "size_bytes", nullable = false)
    private Long sizeBytes;

    /** The distributor member who uploaded it; null for a file Dithari staff uploaded. */
    @Column(name = "uploaded_by_member_id")
    private UUID uploadedByMemberId;

    @Column(name = "uploaded_by_user_id")
    private UUID uploadedByUserId;

    @Column(name = "owner_type", length = 30)
    private String ownerType;

    @Column(name = "owner_id")
    private UUID ownerId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "attached_at")
    private Instant attachedAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
    }

    public boolean isAttached() { return ownerId != null; }

    public boolean belongsTo(String type, UUID id) {
        return ownerId != null && ownerId.equals(id) && type.equals(ownerType);
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getCompanyId() { return companyId; }
    public void setCompanyId(UUID companyId) { this.companyId = companyId; }
    public Purpose getPurpose() { return purpose; }
    public void setPurpose(Purpose purpose) { this.purpose = purpose; }
    public String getObjectKey() { return objectKey; }
    public void setObjectKey(String objectKey) { this.objectKey = objectKey; }
    public String getFileName() { return fileName; }
    public void setFileName(String fileName) { this.fileName = fileName; }
    public String getContentType() { return contentType; }
    public void setContentType(String contentType) { this.contentType = contentType; }
    public long getSizeBytes() { return sizeBytes == null ? 0 : sizeBytes; }
    public void setSizeBytes(long sizeBytes) { this.sizeBytes = sizeBytes; }
    public UUID getUploadedByMemberId() { return uploadedByMemberId; }
    public void setUploadedByMemberId(UUID uploadedByMemberId) { this.uploadedByMemberId = uploadedByMemberId; }
    public UUID getUploadedByUserId() { return uploadedByUserId; }
    public void setUploadedByUserId(UUID uploadedByUserId) { this.uploadedByUserId = uploadedByUserId; }
    public String getOwnerType() { return ownerType; }
    public void setOwnerType(String ownerType) { this.ownerType = ownerType; }
    public UUID getOwnerId() { return ownerId; }
    public void setOwnerId(UUID ownerId) { this.ownerId = ownerId; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getAttachedAt() { return attachedAt; }
    public void setAttachedAt(Instant attachedAt) { this.attachedAt = attachedAt; }
}
