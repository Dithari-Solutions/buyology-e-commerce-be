package com.buyology.ecommerce.distributor.support;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

/**
 * A support ticket between a distributor and Dithari. open: waiting for Dithari; waiting_on_you: Dithari asked the
 * distributor something; resolved: can be reopened for the reopen window, then closes; closed: final.
 * {@code updatedAt} moves only on a real change (a message or a status), so lists sort by activity.
 */
// An explicit entity name: the platform already has a customer-support SupportTicket entity.
@Entity(name = "DistributorSupportTicket")
@Table(name = "distributor_support_tickets")
public class SupportTicket {

    public enum Category { ORDER, PAYMENT, SHIPMENT, RETURN_RMA, PRODUCT_TECHNICAL, ACCOUNT_AGREEMENT, OTHER }
    public enum Priority { LOW, NORMAL, HIGH, URGENT }

    public enum Status {
        OPEN, WAITING_ON_YOU, RESOLVED, CLOSED;

        public String api() { return name().toLowerCase(Locale.ROOT); }
    }

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "number", nullable = false, length = 30, updatable = false)
    private String number;

    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;

    @Column(name = "created_by_member_id", nullable = false, updatable = false)
    private UUID createdByMemberId;

    @Column(name = "created_by_name", nullable = false, length = 160, updatable = false)
    private String createdByName;

    @Enumerated(EnumType.STRING)
    @Column(name = "category", nullable = false, length = 30)
    private Category category;

    @Enumerated(EnumType.STRING)
    @Column(name = "priority", nullable = false, length = 10)
    private Priority priority;

    @Column(name = "subject", nullable = false, length = 120)
    private String subject;

    @Column(name = "link_kind", length = 20)
    private String linkKind;

    @Column(name = "link_ref", length = 64)
    private String linkRef;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status;

    @Column(name = "assignee_user_id")
    private UUID assigneeUserId;

    @Column(name = "assignee_name", length = 160)
    private String assigneeName;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    /** The response deadline the staff overdue notice was last sent for (once per waiting period). */
    @Column(name = "overdue_notified_for")
    private Instant overdueNotifiedFor;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) createdAt = now;
        if (updatedAt == null) updatedAt = createdAt;
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getNumber() { return number; }
    public void setNumber(String number) { this.number = number; }
    public UUID getCompanyId() { return companyId; }
    public void setCompanyId(UUID companyId) { this.companyId = companyId; }
    public UUID getCreatedByMemberId() { return createdByMemberId; }
    public void setCreatedByMemberId(UUID createdByMemberId) { this.createdByMemberId = createdByMemberId; }
    public String getCreatedByName() { return createdByName; }
    public void setCreatedByName(String createdByName) { this.createdByName = createdByName; }
    public Category getCategory() { return category; }
    public void setCategory(Category category) { this.category = category; }
    public Priority getPriority() { return priority; }
    public void setPriority(Priority priority) { this.priority = priority; }
    public String getSubject() { return subject; }
    public void setSubject(String subject) { this.subject = subject; }
    public String getLinkKind() { return linkKind; }
    public void setLinkKind(String linkKind) { this.linkKind = linkKind; }
    public String getLinkRef() { return linkRef; }
    public void setLinkRef(String linkRef) { this.linkRef = linkRef; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public UUID getAssigneeUserId() { return assigneeUserId; }
    public void setAssigneeUserId(UUID assigneeUserId) { this.assigneeUserId = assigneeUserId; }
    public String getAssigneeName() { return assigneeName; }
    public void setAssigneeName(String assigneeName) { this.assigneeName = assigneeName; }
    public Instant getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(Instant resolvedAt) { this.resolvedAt = resolvedAt; }
    public Instant getClosedAt() { return closedAt; }
    public void setClosedAt(Instant closedAt) { this.closedAt = closedAt; }
    public Instant getOverdueNotifiedFor() { return overdueNotifiedFor; }
    public void setOverdueNotifiedFor(Instant overdueNotifiedFor) { this.overdueNotifiedFor = overdueNotifiedFor; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
