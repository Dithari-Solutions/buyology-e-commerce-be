package com.buyology.ecommerce.distributor.payment.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Idempotency ledger for Stripe webhook deliveries: one row per Stripe event id, claimed with an insert
 * that does nothing on conflict, in the same transaction as the work. A replayed or concurrent delivery
 * of the same event claims nothing and changes nothing.
 */
@Entity
@Table(name = "distributor_stripe_events")
public class DistributorStripeEvent {

    @Id
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "event_id", nullable = false, length = 80)
    private String eventId;

    @Column(name = "event_type", nullable = false, length = 80)
    private String eventType;

    @Column(name = "payment_intent_id", length = 80)
    private String paymentIntentId;

    @Column(name = "outcome", length = 40)
    private String outcome;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    public UUID getId() { return id; }
    public String getEventId() { return eventId; }
    public String getEventType() { return eventType; }
    public String getPaymentIntentId() { return paymentIntentId; }
    public String getOutcome() { return outcome; }
    public void setOutcome(String outcome) { this.outcome = outcome; }
    public Instant getReceivedAt() { return receivedAt; }
}
