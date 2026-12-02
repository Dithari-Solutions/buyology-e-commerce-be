package com.buyology.ecommerce.distributor.returns;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** One step of a return's history. */
@Entity
@Table(name = "distributor_return_events")
public class DistributorReturnEvent {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "return_id", nullable = false, updatable = false)
    private UUID returnId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 12, updatable = false)
    private DistributorReturn.Status status;

    @Enumerated(EnumType.STRING)
    @Column(name = "outcome", length = 10, updatable = false)
    private DistributorReturn.Outcome outcome;

    @Column(name = "note", length = 500, updatable = false)
    private String note;

    @Column(name = "actor_id", updatable = false)
    private UUID actorId;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    public DistributorReturnEvent() {
    }

    public DistributorReturnEvent(UUID returnId, DistributorReturn.Status status, DistributorReturn.Outcome outcome,
                                  String note, UUID actorId, Instant occurredAt) {
        this.returnId = returnId;
        this.status = status;
        this.outcome = outcome;
        this.note = note;
        this.actorId = actorId;
        this.occurredAt = occurredAt;
    }

    public UUID getId() { return id; }
    public UUID getReturnId() { return returnId; }
    public DistributorReturn.Status getStatus() { return status; }
    public DistributorReturn.Outcome getOutcome() { return outcome; }
    public String getNote() { return note; }
    public UUID getActorId() { return actorId; }
    public Instant getOccurredAt() { return occurredAt; }
}
