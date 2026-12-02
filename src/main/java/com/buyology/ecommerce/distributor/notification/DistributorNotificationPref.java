package com.buyology.ecommerce.distributor.notification;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * One member's email choice for one event. Only choices that were saved have a row; an event without one
 * sends its email (the default is on).
 */
@Entity
@Table(name = "distributor_notification_prefs")
public class DistributorNotificationPref {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "member_id", nullable = false, updatable = false)
    private UUID memberId;

    @Column(name = "event", nullable = false, length = 40, updatable = false)
    private String event;

    @Column(name = "email", nullable = false)
    private boolean email = true;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }

    public DistributorNotificationPref() {
    }

    public DistributorNotificationPref(UUID memberId, String event, boolean email) {
        this.memberId = memberId;
        this.event = event;
        this.email = email;
    }

    public UUID getId() { return id; }
    public UUID getMemberId() { return memberId; }
    public String getEvent() { return event; }
    public boolean isEmail() { return email; }
    public void setEmail(boolean email) { this.email = email; }
    public Instant getUpdatedAt() { return updatedAt; }
}
