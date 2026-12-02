package com.buyology.ecommerce.distributor.allocation;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** One line of an allocation's history (the dashboard's AllocationEvent). */
@Entity
@Table(name = "distributor_allocation_events")
public class DistributorAllocationEvent {

    public enum Type {
        ALLOCATED, ORDERED, RELEASED, EXTENDED, EXPIRED, ORDER_CANCELLED;

        public String api() { return name().toLowerCase(); }
    }

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "allocation_id", nullable = false, updatable = false)
    private UUID allocationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 20, updatable = false)
    private Type type;

    @Column(name = "units", nullable = false, updatable = false)
    private int units;

    @Column(name = "order_id", updatable = false)
    private UUID orderId;

    @Column(name = "order_number", length = 30, updatable = false)
    private String orderNumber;

    @Column(name = "by_name", nullable = false, length = 160, updatable = false)
    private String byName;

    @Column(name = "note", length = 500, updatable = false)
    private String note;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    public DistributorAllocationEvent() {
    }

    public DistributorAllocationEvent(UUID allocationId, Type type, int units, UUID orderId, String orderNumber,
                                      String byName, String note, Instant occurredAt) {
        this.allocationId = allocationId;
        this.type = type;
        this.units = units;
        this.orderId = orderId;
        this.orderNumber = orderNumber;
        this.byName = byName;
        this.note = note;
        this.occurredAt = occurredAt;
    }

    public UUID getId() { return id; }
    public UUID getAllocationId() { return allocationId; }
    public Type getType() { return type; }
    public int getUnits() { return units; }
    public UUID getOrderId() { return orderId; }
    public String getOrderNumber() { return orderNumber; }
    public String getByName() { return byName; }
    public String getNote() { return note; }
    public Instant getOccurredAt() { return occurredAt; }
}
