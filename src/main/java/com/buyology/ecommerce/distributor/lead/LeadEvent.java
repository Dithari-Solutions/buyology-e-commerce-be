package com.buyology.ecommerce.distributor.lead;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** A step in a lead's history, under the company the lead was assigned to at the time. */
@Entity
@Table(name = "distributor_lead_events")
public class LeadEvent {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "lead_id", nullable = false, updatable = false)
    private UUID leadId;

    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;

    @Column(name = "kind", nullable = false, length = 20, updatable = false)
    private String kind;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "by_name", nullable = false, length = 160, updatable = false)
    private String byName;

    @Column(name = "reason", length = 20, updatable = false)
    private String reason;

    @Column(name = "detail", length = 500, updatable = false)
    private String detail;

    @Column(name = "late", nullable = false, updatable = false)
    private Boolean late = false;

    public LeadEvent() {
    }

    public LeadEvent(UUID leadId, UUID companyId, String kind, Instant occurredAt, String byName) {
        this.leadId = leadId;
        this.companyId = companyId;
        this.kind = kind;
        this.occurredAt = occurredAt;
        this.byName = byName;
    }

    public LeadEvent reason(String value) { this.reason = value; return this; }
    public LeadEvent detail(String value) { this.detail = value; return this; }
    public LeadEvent late(boolean value) { this.late = value; return this; }

    public UUID getId() { return id; }
    public UUID getLeadId() { return leadId; }
    public UUID getCompanyId() { return companyId; }
    public String getKind() { return kind; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getByName() { return byName; }
    public String getReason() { return reason; }
    public String getDetail() { return detail; }
    public boolean isLate() { return Boolean.TRUE.equals(late); }
}
