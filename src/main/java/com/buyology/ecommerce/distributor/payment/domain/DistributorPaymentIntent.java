package com.buyology.ecommerce.distributor.payment.domain;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A Stripe PaymentIntent created for a distributor: which invoices it pays and for how much, as the server
 * computed it. The webhook compares Stripe's amount with {@link #amountMinor} before recording anything.
 * The client secret is handed to the dashboard once and never stored.
 */
@Entity
@Table(name = "distributor_payment_intents")
public class DistributorPaymentIntent {

    public enum Purpose {
        ORDER, INVOICES;

        public String api() { return name().toLowerCase(); }

        public static Purpose fromApi(String value) {
            if (value == null || value.isBlank()) return null;
            try {
                return valueOf(value.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;

    @Column(name = "stripe_payment_intent_id", length = 80)
    private String stripePaymentIntentId;

    @Enumerated(EnumType.STRING)
    @Column(name = "purpose", nullable = false, length = 20)
    private Purpose purpose;

    @Column(name = "order_id")
    private UUID orderId;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "distributor_payment_intent_invoices", joinColumns = @JoinColumn(name = "intent_id"))
    @Column(name = "invoice_id", nullable = false)
    private List<UUID> invoiceIds = new ArrayList<>();

    @Column(name = "amount", nullable = false, precision = 14, scale = 2)
    private BigDecimal amount;

    @Column(name = "amount_minor", nullable = false)
    private Long amountMinor;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    /** Stripe's status, as last seen: requires_payment_method, requires_action, processing, succeeded, canceled. */
    @Column(name = "status", nullable = false, length = 40)
    private String status;

    @Column(name = "created_by_member_id", nullable = false)
    private UUID createdByMemberId;

    @Column(name = "created_by_name", nullable = false, length = 160)
    private String createdByName;

    @Column(name = "card_brand", length = 30)
    private String cardBrand;

    @Column(name = "card_last4", length = 4)
    private String cardLast4;

    @Column(name = "failure_code", length = 80)
    private String failureCode;

    @Column(name = "succeeded_at")
    private Instant succeededAt;

    /** When the payment was applied to the invoices; set once. */
    @Column(name = "recorded_at")
    private Instant recordedAt;

    /** Paid beyond what the invoices still owed when it arrived (two intents paid for one invoice). */
    @Column(name = "unapplied", precision = 14, scale = 2)
    private BigDecimal unapplied;

    @Version
    @Column(name = "version", nullable = false)
    private Long version = 0L;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public boolean isUnfinished() {
        return !"succeeded".equals(status) && !"canceled".equals(status);
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getCompanyId() { return companyId; }
    public void setCompanyId(UUID companyId) { this.companyId = companyId; }
    public String getStripePaymentIntentId() { return stripePaymentIntentId; }
    public void setStripePaymentIntentId(String stripePaymentIntentId) { this.stripePaymentIntentId = stripePaymentIntentId; }
    public Purpose getPurpose() { return purpose; }
    public void setPurpose(Purpose purpose) { this.purpose = purpose; }
    public UUID getOrderId() { return orderId; }
    public void setOrderId(UUID orderId) { this.orderId = orderId; }
    public List<UUID> getInvoiceIds() { return invoiceIds; }
    public void setInvoiceIds(List<UUID> invoiceIds) { this.invoiceIds = invoiceIds; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public long getAmountMinor() { return amountMinor == null ? 0 : amountMinor; }
    public void setAmountMinor(long amountMinor) { this.amountMinor = amountMinor; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public UUID getCreatedByMemberId() { return createdByMemberId; }
    public void setCreatedByMemberId(UUID createdByMemberId) { this.createdByMemberId = createdByMemberId; }
    public String getCreatedByName() { return createdByName; }
    public void setCreatedByName(String createdByName) { this.createdByName = createdByName; }
    public String getCardBrand() { return cardBrand; }
    public void setCardBrand(String cardBrand) { this.cardBrand = cardBrand; }
    public String getCardLast4() { return cardLast4; }
    public void setCardLast4(String cardLast4) { this.cardLast4 = cardLast4; }
    public String getFailureCode() { return failureCode; }
    public void setFailureCode(String failureCode) { this.failureCode = failureCode; }
    public Instant getSucceededAt() { return succeededAt; }
    public void setSucceededAt(Instant succeededAt) { this.succeededAt = succeededAt; }
    public Instant getRecordedAt() { return recordedAt; }
    public void setRecordedAt(Instant recordedAt) { this.recordedAt = recordedAt; }
    public BigDecimal getUnapplied() { return unapplied; }
    public void setUnapplied(BigDecimal unapplied) { this.unapplied = unapplied; }
    public Long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
