package com.buyology.ecommerce.distributor.order.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** One step of an order's status history. */
@Entity
@Table(name = "distributor_order_events")
public class DistributorOrderEvent {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private DistributorOrderStatus status;

    @Column(name = "occurred_at", nullable = false)
    private Instant at;

    @Column(name = "actor_id")
    private UUID actorId;

    @Column(name = "note", length = 500)
    private String note;

    public DistributorOrderEvent() {
    }

    public DistributorOrderEvent(UUID orderId, DistributorOrderStatus status, Instant at, UUID actorId, String note) {
        this.orderId = orderId;
        this.status = status;
        this.at = at;
        this.actorId = actorId;
        this.note = note;
    }

    public UUID getId() { return id; }
    public UUID getOrderId() { return orderId; }
    public DistributorOrderStatus getStatus() { return status; }
    public Instant getAt() { return at; }
    public UUID getActorId() { return actorId; }
    public String getNote() { return note; }
}
