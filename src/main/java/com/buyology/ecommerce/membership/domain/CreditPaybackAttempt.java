package com.buyology.ecommerce.membership.domain;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

/**
 * One Paymob checkout opened to repay a {@link CreditUsage}.
 *
 * <p>This is what ties a callback to a debt. The reference we send Paymob is not covered by its
 * signature, so a member could reuse a signed callback under any reference; the Paymob order id is
 * signed, and it is what we match on. The exact amount is kept beside it, because the amount in a
 * callback can be rewritten too.
 *
 * <p>A row per attempt, not columns on the usage: a member can open checkout twice and pay the first
 * tab, and that payment must still find its debt.
 *
 * <p>No foreign key to the usage, for the reason {@code PaymentAnomaly} has none: this row is written
 * beside a payment path, and a key would take a lock on the parent row.
 */
@Entity
@Table(name = "credit_payback_attempts",
        indexes = {
                @Index(name = "idx_credit_payback_attempts_usage", columnList = "usage_id")
        },
        uniqueConstraints = {
                @UniqueConstraint(name = "uq_credit_payback_attempts_paymob_order", columnNames = {"paymob_order_id"})
        })
public class CreditPaybackAttempt {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "usage_id", nullable = false, updatable = false)
    private UUID usageId;

    @Column(name = "paymob_order_id", nullable = false, updatable = false)
    private Long paymobOrderId;

    /** The reference sent to Paymob, kept so a credit can be labelled without trusting a callback. */
    @Column(name = "merchant_order_id", nullable = false, updatable = false, length = 100)
    private String merchantOrderId;

    /** Exactly what this checkout charges, in {@link #currency}'s smallest unit. */
    @Column(name = "amount_cents", nullable = false, updatable = false)
    private Long amountCents;

    @Column(name = "currency", nullable = false, updatable = false, length = 10)
    private String currency;

    /** When its payment was credited. Paymob can hold two payments under one order; only one counts. */
    @Column(name = "settled_at")
    private Instant settledAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected CreditPaybackAttempt() {
    }

    public CreditPaybackAttempt(UUID usageId, Long paymobOrderId, String merchantOrderId,
                                Long amountCents, String currency) {
        this.usageId = usageId;
        this.paymobOrderId = paymobOrderId;
        this.merchantOrderId = merchantOrderId;
        this.amountCents = amountCents;
        this.currency = currency;
    }

    @PrePersist
    protected void onCreate() {
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getUsageId() { return usageId; }
    public Long getPaymobOrderId() { return paymobOrderId; }
    public String getMerchantOrderId() { return merchantOrderId; }
    public Long getAmountCents() { return amountCents; }
    public String getCurrency() { return currency; }
    public Instant getSettledAt() { return settledAt; }
    public void setSettledAt(Instant settledAt) { this.settledAt = settledAt; }
    public Instant getCreatedAt() { return createdAt; }
}
