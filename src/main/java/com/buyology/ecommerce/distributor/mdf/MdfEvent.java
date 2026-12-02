package com.buyology.ecommerce.distributor.mdf;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** A status change of an MDF request, with who made it ("dithari" for Dithari) and an optional note. */
@Entity
@Table(name = "distributor_mdf_events")
public class MdfEvent {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "request_id", nullable = false, updatable = false)
    private UUID requestId;

    @Column(name = "status", nullable = false, length = 20, updatable = false)
    private String status;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "by_name", nullable = false, length = 160, updatable = false)
    private String byName;

    @Column(name = "note", length = 1000, updatable = false)
    private String note;

    public MdfEvent() {
    }

    public MdfEvent(UUID requestId, String status, Instant occurredAt, String byName, String note) {
        this.requestId = requestId;
        this.status = status;
        this.occurredAt = occurredAt;
        this.byName = byName;
        this.note = note;
    }

    public UUID getId() { return id; }
    public UUID getRequestId() { return requestId; }
    public String getStatus() { return status; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getByName() { return byName; }
    public String getNote() { return note; }
}
