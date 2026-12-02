package com.buyology.ecommerce.distributor.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * One run of the ERPNext catalog sync. At most one row is RUNNING at a time (a partial unique index),
 * which is what keeps the two backend servers from syncing at once.
 */
@Entity
@Table(name = "distributor_catalog_syncs")
public class DistributorCatalogSync {

    public enum Trigger { SCHEDULED, MANUAL }

    public enum Status { RUNNING, SUCCEEDED, FAILED }

    /** Assigned by the claim insert, not generated. */
    @Id
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger_type", nullable = false, length = 20)
    private Trigger trigger;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status;

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "items_seen", nullable = false)
    private Integer itemsSeen = 0;

    @Column(name = "items_created", nullable = false)
    private Integer itemsCreated = 0;

    @Column(name = "items_updated", nullable = false)
    private Integer itemsUpdated = 0;

    @Column(name = "items_removed", nullable = false)
    private Integer itemsRemoved = 0;

    @Column(name = "error", length = 1000)
    private String error;

    @Column(name = "triggered_by")
    private UUID triggeredBy;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public Trigger getTrigger() { return trigger; }
    public void setTrigger(Trigger trigger) { this.trigger = trigger; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getStartedAt() { return startedAt; }
    public void setStartedAt(Instant startedAt) { this.startedAt = startedAt; }
    public Instant getFinishedAt() { return finishedAt; }
    public void setFinishedAt(Instant finishedAt) { this.finishedAt = finishedAt; }
    public int getItemsSeen() { return itemsSeen == null ? 0 : itemsSeen; }
    public void setItemsSeen(int itemsSeen) { this.itemsSeen = itemsSeen; }
    public int getItemsCreated() { return itemsCreated == null ? 0 : itemsCreated; }
    public void setItemsCreated(int itemsCreated) { this.itemsCreated = itemsCreated; }
    public int getItemsUpdated() { return itemsUpdated == null ? 0 : itemsUpdated; }
    public void setItemsUpdated(int itemsUpdated) { this.itemsUpdated = itemsUpdated; }
    public int getItemsRemoved() { return itemsRemoved == null ? 0 : itemsRemoved; }
    public void setItemsRemoved(int itemsRemoved) { this.itemsRemoved = itemsRemoved; }
    public String getError() { return error; }
    public void setError(String error) { this.error = error; }
    public UUID getTriggeredBy() { return triggeredBy; }
    public void setTriggeredBy(UUID triggeredBy) { this.triggeredBy = triggeredBy; }
}
