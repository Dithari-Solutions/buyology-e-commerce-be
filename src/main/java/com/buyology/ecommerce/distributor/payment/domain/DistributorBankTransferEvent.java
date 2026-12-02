package com.buyology.ecommerce.distributor.payment.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** One step of a transfer's timeline: submitted, under_review, approved, rejected, withdrawn, resubmitted. */
@Entity
@Table(name = "distributor_bank_transfer_events")
public class DistributorBankTransferEvent {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "transfer_id", nullable = false)
    private UUID transferId;

    @Column(name = "type", nullable = false, length = 20)
    private String type;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(name = "by_name", nullable = false, length = 160)
    private String byName;

    @Column(name = "actor_id")
    private UUID actorId;

    public DistributorBankTransferEvent() {
    }

    public DistributorBankTransferEvent(UUID transferId, String type, Instant occurredAt, String byName, UUID actorId) {
        this.transferId = transferId;
        this.type = type;
        this.occurredAt = occurredAt;
        this.byName = byName;
        this.actorId = actorId;
    }

    public UUID getId() { return id; }
    public UUID getTransferId() { return transferId; }
    public String getType() { return type; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getByName() { return byName; }
    public UUID getActorId() { return actorId; }
}
