package com.buyology.ecommerce.activity.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * One recorded change: who changed which order, product, store, staff account or role, and when.
 * Table from V98__activity_events.sql; read by {@code GET /api/admin/activity}.
 */
@Entity
@Table(name = "activity_events")
public class ActivityEvent {

    @Id
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** users.id of the staff member; null when the server or a scheduled job made the change. */
    @Column(name = "actor_id")
    private UUID actorId;

    @Column(name = "action", nullable = false, length = 60)
    private String action;

    @Column(name = "entity_type", nullable = false, length = 30)
    private String entityType;

    @Column(name = "entity_id", length = 100)
    private String entityId;

    @Column(name = "entity_label", length = 300)
    private String entityLabel;

    @Column(name = "store_id")
    private UUID storeId;

    /** JSON list of {field, from, to}. */
    @Column(name = "changes", columnDefinition = "TEXT")
    private String changes;

    @Column(name = "note", length = 1000)
    private String note;

    @Column(name = "outcome", nullable = false, length = 20)
    private String outcome = "SUCCESS";

    @Column(name = "source_audit_id")
    private UUID sourceAuditId;

    @PrePersist
    protected void onCreate() {
        if (id == null) id = UUID.randomUUID();
        if (createdAt == null) createdAt = Instant.now();
        if (outcome == null) outcome = "SUCCESS";
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public UUID getActorId() { return actorId; }
    public void setActorId(UUID actorId) { this.actorId = actorId; }
    public String getAction() { return action; }
    public void setAction(String action) { this.action = action; }
    public String getEntityType() { return entityType; }
    public void setEntityType(String entityType) { this.entityType = entityType; }
    public String getEntityId() { return entityId; }
    public void setEntityId(String entityId) { this.entityId = entityId; }
    public String getEntityLabel() { return entityLabel; }
    public void setEntityLabel(String entityLabel) { this.entityLabel = entityLabel; }
    public UUID getStoreId() { return storeId; }
    public void setStoreId(UUID storeId) { this.storeId = storeId; }
    public String getChanges() { return changes; }
    public void setChanges(String changes) { this.changes = changes; }
    public String getNote() { return note; }
    public void setNote(String note) { this.note = note; }
    public String getOutcome() { return outcome; }
    public void setOutcome(String outcome) { this.outcome = outcome; }
    public UUID getSourceAuditId() { return sourceAuditId; }
    public void setSourceAuditId(UUID sourceAuditId) { this.sourceAuditId = sourceAuditId; }
}
