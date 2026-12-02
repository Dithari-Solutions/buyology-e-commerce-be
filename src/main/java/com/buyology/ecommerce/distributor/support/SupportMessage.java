package com.buyology.ecommerce.distributor.support;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** One message of a ticket's thread, from the distributor or from Dithari; attachments are files owned by it. */
// An explicit entity name: the platform already has a customer-support SupportTicket entity.
@Entity(name = "DistributorSupportMessage")
@Table(name = "distributor_support_messages")
public class SupportMessage {

    public static final String DISTRIBUTOR = "distributor";
    public static final String DITHARI = "dithari";

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "ticket_id", nullable = false, updatable = false)
    private UUID ticketId;

    @Column(name = "sender", nullable = false, length = 12, updatable = false)
    private String sender;

    @Column(name = "author_member_id", updatable = false)
    private UUID authorMemberId;

    @Column(name = "author_user_id", updatable = false)
    private UUID authorUserId;

    @Column(name = "author_name", nullable = false, length = 160, updatable = false)
    private String authorName;

    @Column(name = "body", nullable = false, length = 4000, updatable = false)
    private String body;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public SupportMessage() {
    }

    public SupportMessage(UUID ticketId, String sender, UUID authorMemberId, UUID authorUserId, String authorName, String body,
                          Instant createdAt) {
        this.ticketId = ticketId;
        this.sender = sender;
        this.authorMemberId = authorMemberId;
        this.authorUserId = authorUserId;
        this.authorName = authorName;
        this.body = body;
        this.createdAt = createdAt;
    }

    public UUID getId() { return id; }
    public UUID getTicketId() { return ticketId; }
    public String getSender() { return sender; }
    public UUID getAuthorMemberId() { return authorMemberId; }
    public UUID getAuthorUserId() { return authorUserId; }
    public String getAuthorName() { return authorName; }
    public String getBody() { return body; }
    public Instant getCreatedAt() { return createdAt; }
}
