package com.buyology.ecommerce.auth.domain;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "refresh_tokens", indexes = @Index(name = "idx_refresh_tokens_family", columnList = "family_id"))
public class RefreshToken {

    /**
     * Why a token stopped being usable. Only {@link #ROTATED} earns the reuse grace in
     * {@code TokenService.rotateTokens}: the other reasons mean someone ended the session on purpose.
     */
    public enum RevokeReason {
        ROTATED,
        LOGOUT,
        PASSWORD_RESET,
        ADMIN_ACTION,
        REPLAY
    }

    @Id
    @GeneratedValue
    @Column(columnDefinition = "uuid")
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "auth_id", nullable = false, foreignKey = @ForeignKey(name = "fk_refresh_token_auth"))
    private AuthCredentials authCredential;

    @Column(nullable = false, unique = true)
    private String token;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(nullable = false)
    private boolean revoked = false;

    @Column(name = "device_info", length = 500)
    private String deviceInfo;

    /**
     * Which client this session belongs to — "web", "dashboard" or "mobile" — captured once when
     * the token is issued and reused for every access token rotated out of it.
     *
     * <p>It is the access token's audience, and for a privileged account the audience decides
     * whether the request is authenticated at all: {@code JwtAuthenticationFilter} drops the
     * authentication of any admin/supplier principal whose token is not audience "dashboard".
     * Deriving it from the X-Client-Type header on every call meant one refresh sent without that
     * header re-minted an admin's token as "web" and signed them out. Stored here, rotation cannot
     * change what the session is.
     *
     * <p>Null on sessions issued before this column existed; those fall back to the header.
     */
    @Column(name = "client_type", length = 20)
    private String clientType;

    /**
     * Every token rotated out of one sign-in shares this, which is what lets a replay or a logout end
     * the whole session. Null on tokens issued before the column existed.
     */
    @Column(name = "family_id")
    private UUID familyId;

    /** When that sign-in happened. Rotation copies it forward so a session cannot renew itself forever. */
    @Column(name = "session_started_at")
    private Instant sessionStartedAt;

    /**
     * The login's token version when this token was issued. A password reset bumps the login's, which
     * ends a token that slipped past the reset's bulk revoke: see {@code TokenService.rotateTokens}.
     * Null on tokens issued before the column existed, or by the previous image during a deploy.
     */
    @Column(name = "token_version")
    private Integer tokenVersion;

    /** Why this token was revoked. Null on tokens revoked before the column existed. */
    @Enumerated(EnumType.STRING)
    @Column(name = "revoke_reason", length = 20)
    private RevokeReason revokeReason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    // ----------------------
    // Constructors
    // ----------------------
    public RefreshToken() {
    }

    public RefreshToken(AuthCredentials authCredentials, String token, Instant expiresAt, String deviceInfo) {
        this.authCredential = authCredentials;
        this.token = token;
        this.expiresAt = expiresAt;
        this.deviceInfo = deviceInfo;
    }

    // ----------------------
    // Getters & Setters
    // ----------------------
    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public AuthCredentials getAuthCredential() {
        return authCredential;
    }

    public void setAuthCredential(AuthCredentials authCredentials) {
        this.authCredential = authCredentials;
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }

    public boolean isRevoked() {
        return revoked;
    }

    public void setRevoked(boolean revoked) {
        this.revoked = revoked;
    }

    public String getDeviceInfo() {
        return deviceInfo;
    }

    public void setDeviceInfo(String deviceInfo) {
        this.deviceInfo = deviceInfo;
    }

    public String getClientType() {
        return clientType;
    }

    public void setClientType(String clientType) {
        this.clientType = clientType;
    }

    public UUID getFamilyId() {
        return familyId;
    }

    public void setFamilyId(UUID familyId) {
        this.familyId = familyId;
    }

    public Instant getSessionStartedAt() {
        return sessionStartedAt;
    }

    public void setSessionStartedAt(Instant sessionStartedAt) {
        this.sessionStartedAt = sessionStartedAt;
    }

    public Integer getTokenVersion() {
        return tokenVersion;
    }

    public void setTokenVersion(Integer tokenVersion) {
        this.tokenVersion = tokenVersion;
    }

    public RevokeReason getRevokeReason() {
        return revokeReason;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    // ----------------------
    // Utility methods
    // ----------------------
    public boolean isExpired() {
        return Instant.now().isAfter(this.expiresAt);
    }

    public void revoke() {
        revoke(RevokeReason.ROTATED);
    }

    public void revoke(RevokeReason reason) {
        this.revoked = true;
        this.revokeReason = reason;
        this.updatedAt = Instant.now();
    }

    @PreUpdate
    public void preUpdate() {
        this.updatedAt = Instant.now();
    }
}
