package com.buyology.ecommerce.distributor.reseller;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * A step in a reseller's history: invited, invite_resent, joined, level_changed (from/to), suspended, reactivated
 * (reason) or converted_from_lead (lead number). {@code byName} is "" when the reseller itself did it.
 */
@Entity
@Table(name = "distributor_reseller_events")
public class ResellerEvent {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "reseller_id", nullable = false, updatable = false)
    private UUID resellerId;

    @Column(name = "kind", nullable = false, length = 30, updatable = false)
    private String kind;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "by_name", nullable = false, length = 160, updatable = false)
    private String byName;

    @Column(name = "reason", length = 500, updatable = false)
    private String reason;

    @Column(name = "from_level", length = 10, updatable = false)
    private String fromLevel;

    @Column(name = "to_level", length = 10, updatable = false)
    private String toLevel;

    @Column(name = "lead_number", length = 20, updatable = false)
    private String leadNumber;

    public ResellerEvent() {
    }

    public ResellerEvent(UUID resellerId, String kind, Instant occurredAt, String byName) {
        this.resellerId = resellerId;
        this.kind = kind;
        this.occurredAt = occurredAt;
        this.byName = byName == null ? "" : byName;
    }

    public ResellerEvent reason(String value) { this.reason = value; return this; }
    public ResellerEvent levels(String from, String to) { this.fromLevel = from; this.toLevel = to; return this; }
    public ResellerEvent lead(String number) { this.leadNumber = number; return this; }

    public UUID getId() { return id; }
    public UUID getResellerId() { return resellerId; }
    public String getKind() { return kind; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getByName() { return byName; }
    public String getReason() { return reason; }
    public String getFromLevel() { return fromLevel; }
    public String getToLevel() { return toLevel; }
    public String getLeadNumber() { return leadNumber; }
}
