package com.buyology.ecommerce.distributor.lead;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** A note a distributor's team member wrote on a lead, under that distributor. */
@Entity
@Table(name = "distributor_lead_notes")
public class LeadNote {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "lead_id", nullable = false, updatable = false)
    private UUID leadId;

    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;

    @Column(name = "author_member_id", updatable = false)
    private UUID authorMemberId;

    @Column(name = "author_name", nullable = false, length = 160, updatable = false)
    private String authorName;

    @Column(name = "body", nullable = false, length = 2000, updatable = false)
    private String body;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public LeadNote() {
    }

    public LeadNote(UUID leadId, UUID companyId, UUID authorMemberId, String authorName, String body, Instant createdAt) {
        this.leadId = leadId;
        this.companyId = companyId;
        this.authorMemberId = authorMemberId;
        this.authorName = authorName;
        this.body = body;
        this.createdAt = createdAt;
    }

    public UUID getId() { return id; }
    public UUID getLeadId() { return leadId; }
    public UUID getCompanyId() { return companyId; }
    public UUID getAuthorMemberId() { return authorMemberId; }
    public String getAuthorName() { return authorName; }
    public String getBody() { return body; }
    public Instant getCreatedAt() { return createdAt; }
}
