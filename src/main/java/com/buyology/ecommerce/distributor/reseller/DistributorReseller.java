package com.buyology.ecommerce.distributor.reseller;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

/**
 * A reseller in a distributor's own network. Resellers do not sign in in this checkpoint: an invite is this record
 * plus an email, and the distributor marks the reseller active once it has joined.
 */
@Entity
@Table(name = "distributor_resellers")
public class DistributorReseller {

    public enum Status {
        INVITED, ACTIVE, SUSPENDED;

        public String api() { return name().toLowerCase(Locale.ROOT); }
    }

    public enum PriceLevel {
        LEVEL_1, LEVEL_2, LEVEL_3;

        public String api() { return name().toLowerCase(Locale.ROOT); }

        public static PriceLevel fromApi(String value) {
            if (value == null || value.isBlank()) return null;
            try {
                return valueOf(value.trim().toUpperCase(Locale.ROOT));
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

    @Column(name = "company_name", nullable = false, length = 120)
    private String companyName;

    @Column(name = "city", nullable = false, length = 60)
    private String city;

    @Column(name = "country", nullable = false, length = 2)
    private String country;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status;

    @Enumerated(EnumType.STRING)
    @Column(name = "price_level", nullable = false, length = 10)
    private PriceLevel priceLevel;

    @Column(name = "account_manager_id", nullable = false)
    private UUID accountManagerId;

    @Column(name = "contacts_json", nullable = false, columnDefinition = "TEXT")
    private String contactsJson;

    @Column(name = "addresses_json", nullable = false, columnDefinition = "TEXT")
    private String addressesJson;

    @Column(name = "invite_email", length = 160)
    private String inviteEmail;

    @Column(name = "invite_sent_at")
    private Instant inviteSentAt;

    @Column(name = "invite_last_sent_at")
    private Instant inviteLastSentAt;

    @Column(name = "invite_send_count", nullable = false)
    private Integer inviteSendCount = 0;

    @Column(name = "joined_at")
    private Instant joinedAt;

    @Column(name = "suspended_at")
    private Instant suspendedAt;

    @Column(name = "suspended_by", length = 160)
    private String suspendedBy;

    @Column(name = "suspension_reason", length = 500)
    private String suspensionReason;

    @Column(name = "lead_number", length = 20)
    private String leadNumber;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getCompanyId() { return companyId; }
    public void setCompanyId(UUID companyId) { this.companyId = companyId; }
    public String getCompanyName() { return companyName; }
    public void setCompanyName(String companyName) { this.companyName = companyName; }
    public String getCity() { return city; }
    public void setCity(String city) { this.city = city; }
    public String getCountry() { return country; }
    public void setCountry(String country) { this.country = country; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public PriceLevel getPriceLevel() { return priceLevel; }
    public void setPriceLevel(PriceLevel priceLevel) { this.priceLevel = priceLevel; }
    public UUID getAccountManagerId() { return accountManagerId; }
    public void setAccountManagerId(UUID accountManagerId) { this.accountManagerId = accountManagerId; }
    public String getContactsJson() { return contactsJson; }
    public void setContactsJson(String contactsJson) { this.contactsJson = contactsJson; }
    public String getAddressesJson() { return addressesJson; }
    public void setAddressesJson(String addressesJson) { this.addressesJson = addressesJson; }
    public String getInviteEmail() { return inviteEmail; }
    public void setInviteEmail(String inviteEmail) { this.inviteEmail = inviteEmail; }
    public Instant getInviteSentAt() { return inviteSentAt; }
    public void setInviteSentAt(Instant inviteSentAt) { this.inviteSentAt = inviteSentAt; }
    public Instant getInviteLastSentAt() { return inviteLastSentAt; }
    public void setInviteLastSentAt(Instant inviteLastSentAt) { this.inviteLastSentAt = inviteLastSentAt; }
    public int getInviteSendCount() { return inviteSendCount == null ? 0 : inviteSendCount; }
    public void setInviteSendCount(int inviteSendCount) { this.inviteSendCount = inviteSendCount; }
    public Instant getJoinedAt() { return joinedAt; }
    public void setJoinedAt(Instant joinedAt) { this.joinedAt = joinedAt; }
    public Instant getSuspendedAt() { return suspendedAt; }
    public void setSuspendedAt(Instant suspendedAt) { this.suspendedAt = suspendedAt; }
    public String getSuspendedBy() { return suspendedBy; }
    public void setSuspendedBy(String suspendedBy) { this.suspendedBy = suspendedBy; }
    public String getSuspensionReason() { return suspensionReason; }
    public void setSuspensionReason(String suspensionReason) { this.suspensionReason = suspensionReason; }
    public String getLeadNumber() { return leadNumber; }
    public void setLeadNumber(String leadNumber) { this.leadNumber = leadNumber; }
    public Long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
