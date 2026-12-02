package com.buyology.ecommerce.distributor.reseller;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** A note a team member wrote on a reseller (seen by the company's members who may view resellers). */
@Entity
@Table(name = "distributor_reseller_notes")
public class ResellerNote {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "reseller_id", nullable = false, updatable = false)
    private UUID resellerId;

    @Column(name = "author_member_id", updatable = false)
    private UUID authorMemberId;

    @Column(name = "author_name", nullable = false, length = 160, updatable = false)
    private String authorName;

    @Column(name = "body", nullable = false, length = 2000, updatable = false)
    private String body;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public ResellerNote() {
    }

    public ResellerNote(UUID resellerId, UUID authorMemberId, String authorName, String body, Instant createdAt) {
        this.resellerId = resellerId;
        this.authorMemberId = authorMemberId;
        this.authorName = authorName;
        this.body = body;
        this.createdAt = createdAt;
    }

    public UUID getId() { return id; }
    public UUID getResellerId() { return resellerId; }
    public UUID getAuthorMemberId() { return authorMemberId; }
    public String getAuthorName() { return authorName; }
    public String getBody() { return body; }
    public Instant getCreatedAt() { return createdAt; }
}
