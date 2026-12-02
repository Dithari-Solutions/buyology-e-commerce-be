package com.buyology.ecommerce.distributor.quote;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** One entry of a quote's thread: the request, an offer, a counter-offer, a message or a status change. */
@Entity
@Table(name = "distributor_quote_messages")
public class DistributorQuoteMessage {

    public enum Side { DISTRIBUTOR, DITHARI }

    public enum Kind {
        REQUEST, OFFER, COUNTER, MESSAGE, STATUS;

        public String api() { return name().toLowerCase(); }
    }

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "quote_id", nullable = false, updatable = false)
    private UUID quoteId;

    @Enumerated(EnumType.STRING)
    @Column(name = "side", nullable = false, length = 12, updatable = false)
    private Side side;

    @Column(name = "author_name", nullable = false, length = 160, updatable = false)
    private String authorName;

    @Column(name = "author_id", updatable = false)
    private UUID authorId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 10, updatable = false)
    private Kind kind;

    @Column(name = "body", length = 2000, updatable = false)
    private String body;

    /** For STATUS entries: the status the quote moved to, in the dashboard's spelling. */
    @Column(name = "status", length = 12, updatable = false)
    private String status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public DistributorQuoteMessage() {
    }

    public DistributorQuoteMessage(UUID quoteId, Side side, String authorName, UUID authorId, Kind kind, String body,
                                   String status, Instant createdAt) {
        this.quoteId = quoteId;
        this.side = side;
        this.authorName = authorName;
        this.authorId = authorId;
        this.kind = kind;
        this.body = body;
        this.status = status;
        this.createdAt = createdAt;
    }

    public UUID getId() { return id; }
    public UUID getQuoteId() { return quoteId; }
    public Side getSide() { return side; }
    public String getAuthorName() { return authorName; }
    public UUID getAuthorId() { return authorId; }
    public Kind getKind() { return kind; }
    public String getBody() { return body; }
    public String getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
}
