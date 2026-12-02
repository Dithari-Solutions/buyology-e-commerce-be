package com.buyology.ecommerce.distributor.agreement;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** A renewal or amendment request the distributor raised, as the support ticket it became. */
@Entity
@Table(name = "distributor_agreement_requests")
public class AgreementRequest {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "agreement_id", nullable = false, updatable = false)
    private UUID agreementId;

    @Column(name = "ticket_id", nullable = false, updatable = false)
    private UUID ticketId;

    @Column(name = "ticket_number", nullable = false, length = 30, updatable = false)
    private String ticketNumber;

    @Column(name = "kind", nullable = false, length = 20, updatable = false)
    private String kind;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "by_name", nullable = false, length = 160, updatable = false)
    private String byName;

    public AgreementRequest() {
    }

    public AgreementRequest(UUID agreementId, UUID ticketId, String ticketNumber, String kind, Instant requestedAt, String byName) {
        this.agreementId = agreementId;
        this.ticketId = ticketId;
        this.ticketNumber = ticketNumber;
        this.kind = kind;
        this.requestedAt = requestedAt;
        this.byName = byName;
    }

    public UUID getId() { return id; }
    public UUID getAgreementId() { return agreementId; }
    public UUID getTicketId() { return ticketId; }
    public String getTicketNumber() { return ticketNumber; }
    public String getKind() { return kind; }
    public Instant getRequestedAt() { return requestedAt; }
    public String getByName() { return byName; }
}
