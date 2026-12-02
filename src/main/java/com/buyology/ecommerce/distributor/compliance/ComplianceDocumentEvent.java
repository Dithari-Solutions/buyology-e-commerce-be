package com.buyology.ecommerce.distributor.compliance;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** An upload or a review of a compliance document, with who did it ("dithari" for Dithari) and an optional note. */
@Entity
@Table(name = "distributor_compliance_document_events")
public class ComplianceDocumentEvent {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "document_id", nullable = false, updatable = false)
    private UUID documentId;

    @Column(name = "status", nullable = false, length = 20, updatable = false)
    private String status;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "by_name", nullable = false, length = 160, updatable = false)
    private String byName;

    @Column(name = "note", length = 1000, updatable = false)
    private String note;

    public ComplianceDocumentEvent() {
    }

    public ComplianceDocumentEvent(UUID documentId, String status, Instant occurredAt, String byName, String note) {
        this.documentId = documentId;
        this.status = status;
        this.occurredAt = occurredAt;
        this.byName = byName;
        this.note = note;
    }

    public UUID getId() { return id; }
    public UUID getDocumentId() { return documentId; }
    public String getStatus() { return status; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getByName() { return byName; }
    public String getNote() { return note; }
}
