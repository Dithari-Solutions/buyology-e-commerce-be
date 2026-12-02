package com.buyology.ecommerce.distributor.support;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** A status change of a ticket and who made it ("dithari" for Dithari). */
// An explicit entity name: the platform already has a customer-support SupportTicket entity.
@Entity(name = "DistributorSupportEvent")
@Table(name = "distributor_support_events")
public class SupportEvent {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "ticket_id", nullable = false, updatable = false)
    private UUID ticketId;

    @Column(name = "status", nullable = false, length = 20, updatable = false)
    private String status;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "by_name", nullable = false, length = 160, updatable = false)
    private String byName;

    public SupportEvent() {
    }

    public SupportEvent(UUID ticketId, String status, Instant occurredAt, String byName) {
        this.ticketId = ticketId;
        this.status = status;
        this.occurredAt = occurredAt;
        this.byName = byName;
    }

    public UUID getId() { return id; }
    public UUID getTicketId() { return ticketId; }
    public String getStatus() { return status; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getByName() { return byName; }
}
