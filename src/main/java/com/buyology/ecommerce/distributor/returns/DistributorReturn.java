package com.buyology.ecommerce.distributor.returns;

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

/** A return (RMA) on units of one delivered order line. */
@Entity
@Table(name = "distributor_returns")
public class DistributorReturn {

    public enum Reason {
        DEAD_ON_ARRIVAL, DEFECTIVE, DAMAGED_IN_TRANSIT, WRONG_ITEM;

        public String api() { return name().toLowerCase(); }

        public static Reason fromApi(String value) {
            if (value == null) return null;
            try {
                return valueOf(value.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                return null;
            }
        }

        /** Arrival problems are reported within the return window; a defect is a warranty matter. */
        public boolean arrival() { return this != DEFECTIVE; }
    }

    public enum Resolution {
        REPAIR, REPLACE, REFUND, CREDIT_NOTE;

        public String api() { return name().toLowerCase(); }

        public static Resolution fromApi(String value) {
            if (value == null) return null;
            try {
                return valueOf(value.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    public enum Status {
        REQUESTED, APPROVED, RECEIVED, RESOLVED, REJECTED;

        public String api() { return name().toLowerCase(); }
    }

    public enum Outcome {
        REPLACED, CREDITED;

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

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Column(name = "order_line_id", nullable = false, updatable = false)
    private UUID orderLineId;

    @Column(name = "line_key", nullable = false, length = 80, updatable = false)
    private String lineKey;

    @Column(name = "product_name", nullable = false, length = 255, updatable = false)
    private String productName;

    @Column(name = "sku", nullable = false, length = 140, updatable = false)
    private String sku;

    @Column(name = "quantity", nullable = false, updatable = false)
    private int quantity;

    /** What one unit of the line cost (one package, for a package line). */
    @Column(name = "unit_price", nullable = false, precision = 14, scale = 2, updatable = false)
    private BigDecimal unitPrice;

    @Column(name = "serials_json", nullable = false, columnDefinition = "TEXT", updatable = false)
    private String serialsJson;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason", nullable = false, length = 30, updatable = false)
    private Reason reason;

    @Column(name = "description", nullable = false, length = 2000, updatable = false)
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "resolution", nullable = false, length = 20, updatable = false)
    private Resolution resolution;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 12)
    private Status status = Status.REQUESTED;

    @Enumerated(EnumType.STRING)
    @Column(name = "outcome", length = 10)
    private Outcome outcome;

    @Column(name = "rejection_reason", length = 500)
    private String rejectionReason;

    @Column(name = "credit_note_id")
    private UUID creditNoteId;

    @Column(name = "created_by_member_id", nullable = false, updatable = false)
    private UUID createdByMemberId;

    @Column(name = "created_by_name", nullable = false, length = 160, updatable = false)
    private String createdByName;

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
    public UUID getOrderId() { return orderId; }
    public void setOrderId(UUID orderId) { this.orderId = orderId; }
    public UUID getOrderLineId() { return orderLineId; }
    public void setOrderLineId(UUID orderLineId) { this.orderLineId = orderLineId; }
    public String getLineKey() { return lineKey; }
    public void setLineKey(String lineKey) { this.lineKey = lineKey; }
    public String getProductName() { return productName; }
    public void setProductName(String productName) { this.productName = productName; }
    public String getSku() { return sku; }
    public void setSku(String sku) { this.sku = sku; }
    public int getQuantity() { return quantity; }
    public void setQuantity(int quantity) { this.quantity = quantity; }
    public BigDecimal getUnitPrice() { return unitPrice; }
    public void setUnitPrice(BigDecimal unitPrice) { this.unitPrice = unitPrice; }
    public String getSerialsJson() { return serialsJson; }
    public void setSerialsJson(String serialsJson) { this.serialsJson = serialsJson; }
    public Reason getReason() { return reason; }
    public void setReason(Reason reason) { this.reason = reason; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public Resolution getResolution() { return resolution; }
    public void setResolution(Resolution resolution) { this.resolution = resolution; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Outcome getOutcome() { return outcome; }
    public void setOutcome(Outcome outcome) { this.outcome = outcome; }
    public String getRejectionReason() { return rejectionReason; }
    public void setRejectionReason(String rejectionReason) { this.rejectionReason = rejectionReason; }
    public UUID getCreditNoteId() { return creditNoteId; }
    public void setCreditNoteId(UUID creditNoteId) { this.creditNoteId = creditNoteId; }
    public UUID getCreatedByMemberId() { return createdByMemberId; }
    public void setCreatedByMemberId(UUID createdByMemberId) { this.createdByMemberId = createdByMemberId; }
    public String getCreatedByName() { return createdByName; }
    public void setCreatedByName(String createdByName) { this.createdByName = createdByName; }
    public long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
