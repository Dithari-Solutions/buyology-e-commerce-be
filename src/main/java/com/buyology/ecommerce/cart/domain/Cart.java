package com.buyology.ecommerce.cart.domain;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "carts")
public class Cart {

    public enum CartStatus {
        ACTIVE, CHECKED_OUT, ABANDONED
    }

    @Id
    @GeneratedValue
    private UUID id;

    /**
     * Optimistic-locking version, the net under the row lock: see {@code CartRowLock}. Every cart
     * write takes that lock first, so this should never fire; if a writer forgets it, the conflict is
     * an error somebody can see instead of a stored total that is quietly wrong.
     */
    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "auth_credential_id", nullable = false)
    private AuthCredentials authCredential;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 20, nullable = false)
    private CartStatus status = CartStatus.ACTIVE;

    @Column(name = "total_price", precision = 12, scale = 2, nullable = false)
    private BigDecimal totalPrice = BigDecimal.ZERO;

    /** ISO 3166-1 alpha-3 country code (e.g. "AZE", "ARE"). Set when the first item is added. */
    @Column(name = "country_code", length = 3)
    private String countryCode;

    /** ISO 4217 currency code (e.g. "AZN", "AED"). Derived from the country at item-add time. */
    @Column(name = "currency", length = 3)
    private String currency;

    /** Updated only by a successful add, never by reads/repricing/removal. */
    @Column(name = "last_added_at")
    private Instant lastAddedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /**
     * When an abandoned-cart reminder was last sent for this cart, or null if never.
     *
     * <p>Read-only from JPA's side and stamped by a direct UPDATE in the reminder repository,
     * because {@code @PreUpdate} below moves {@code updatedAt} on any save: stamping this through
     * the entity would make the cart look freshly touched, push it past the quiet window, and leave
     * {@code reminderSentAt < updatedAt} — which is precisely the condition that re-arms a
     * reminder. The cart would then be reminded about on every sweep, forever.
     */
    @Column(name = "reminder_sent_at", insertable = false, updatable = false)
    private Instant reminderSentAt;

    public Cart() {
    }

    public Cart(AuthCredentials authCredential) {
        this.authCredential = authCredential;
        this.status = CartStatus.ACTIVE;
        this.totalPrice = BigDecimal.ZERO;
    }

    @PrePersist
    public void prePersist() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
        if (this.status == null) this.status = CartStatus.ACTIVE;
        if (this.totalPrice == null) this.totalPrice = BigDecimal.ZERO;
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }

    public Long getVersion() { return version; }

    public AuthCredentials getAuthCredential() { return authCredential; }
    public void setAuthCredential(AuthCredentials authCredential) { this.authCredential = authCredential; }

    public CartStatus getStatus() { return status; }
    public void setStatus(CartStatus status) { this.status = status; }

    public BigDecimal getTotalPrice() { return totalPrice; }
    public void setTotalPrice(BigDecimal totalPrice) { this.totalPrice = totalPrice; }

    public String getCountryCode() { return countryCode; }
    public void setCountryCode(String countryCode) { this.countryCode = countryCode; }

    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }

    public Instant getLastAddedAt() { return lastAddedAt; }
    public void setLastAddedAt(Instant value) { lastAddedAt = value; }

    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Instant getReminderSentAt() { return reminderSentAt; }
}
