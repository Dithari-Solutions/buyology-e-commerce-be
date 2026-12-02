package com.buyology.ecommerce.distributor.sellout;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** A step in a report's history: submitted, resubmitted, accepted or correction_requested. */
@Entity
@Table(name = "distributor_sell_out_events")
public class SellOutEvent {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "report_id", nullable = false, updatable = false)
    private UUID reportId;

    @Column(name = "kind", nullable = false, length = 30, updatable = false)
    private String kind;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "by_name", nullable = false, length = 160, updatable = false)
    private String byName;

    @Column(name = "comment", length = 1000, updatable = false)
    private String comment;

    public SellOutEvent() {
    }

    public SellOutEvent(UUID reportId, String kind, Instant occurredAt, String byName, String comment) {
        this.reportId = reportId;
        this.kind = kind;
        this.occurredAt = occurredAt;
        this.byName = byName;
        this.comment = comment;
    }

    public UUID getId() { return id; }
    public UUID getReportId() { return reportId; }
    public String getKind() { return kind; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getByName() { return byName; }
    public String getComment() { return comment; }
}
