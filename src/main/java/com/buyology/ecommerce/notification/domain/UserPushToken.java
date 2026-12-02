package com.buyology.ecommerce.notification.domain;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.UUID;

/**
 * Stores a customer's FCM device token so the ecommerce backend can send
 * push notifications. One row per user per device type — updated on re-register.
 *
 * <p>A device token belongs to one account at a time: registering it removes it from every other
 * account first, and signing out of the session that registered it removes it (V96).
 */
@Entity
@Table(
        name = "user_push_tokens",
        indexes = {
                @Index(name = "idx_push_token_user_id", columnList = "user_id"),
                @Index(name = "idx_push_token_fcm_token", columnList = "fcm_token"),
        },
        uniqueConstraints = {
                @UniqueConstraint(name = "uq_push_token_user_device",
                        columnNames = {"user_id", "device_type"})
        }
)
public class UserPushToken {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "fcm_token", nullable = false, length = 512)
    private String fcmToken;

    @Enumerated(EnumType.STRING)
    @Column(name = "device_type", nullable = false, length = 10)
    private DeviceType deviceType;

    /**
     * The sign-in session (refresh-token family) the device registered under, so signing out of it
     * removes the token even when the app's access token has expired. Null on rows from before V96 and
     * on registrations made with an access token that names no session.
     */
    @Column(name = "session_id")
    private UUID sessionId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public enum DeviceType { IOS, ANDROID }

    @PrePersist
    void prePersist() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void preUpdate() {
        this.updatedAt = Instant.now();
    }

    // ── Getters & Setters ─────────────────────────────────────────────────────

    public UUID getId() { return id; }

    public UUID getUserId() { return userId; }
    public void setUserId(UUID userId) { this.userId = userId; }

    public String getFcmToken() { return fcmToken; }
    public void setFcmToken(String fcmToken) { this.fcmToken = fcmToken; }

    public DeviceType getDeviceType() { return deviceType; }
    public void setDeviceType(DeviceType deviceType) { this.deviceType = deviceType; }

    public UUID getSessionId() { return sessionId; }
    public void setSessionId(UUID sessionId) { this.sessionId = sessionId; }

    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
