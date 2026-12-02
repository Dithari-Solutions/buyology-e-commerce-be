package com.buyology.ecommerce.distributor.lead;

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
 * A lead Dithari passed on to a distributor: a business that wants to resell, or a large customer enquiry.
 * new → accepted or declined (within the response window); after accepting: contacted → qualified → converted
 * (a reseller invite), or lost at any step. It belongs to the distributor it is assigned to now.
 */
@Entity
@Table(name = "distributor_leads")
public class DistributorLead {

    public enum Kind { RESELLER_APPLICATION, CUSTOMER_ENQUIRY }
    public enum Source { WEBSITE, DITHARI_SALES, TRADE_SHOW, REFERRAL }
    public enum Frequency { MONTHLY, ONE_OFF }
    public enum Status { NEW, ACCEPTED, DECLINED, CONTACTED, QUALIFIED, CONVERTED, LOST }
    public enum DeclineReason { OUTSIDE_TERRITORY, NO_CAPACITY, NOT_A_FIT, DUPLICATE, OTHER }
    public enum LostReason { NO_RESPONSE, PRICE, WENT_ELSEWHERE, NOT_QUALIFIED, OTHER }

    public static String api(Enum<?> value) {
        return value == null ? null : value.name().toLowerCase(Locale.ROOT);
    }

    public static <E extends Enum<E>> E fromApi(Class<E> type, String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Enum.valueOf(type, value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "number", nullable = false, length = 20, updatable = false)
    private String number;

    @Column(name = "company_id", nullable = false)
    private UUID companyId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 30)
    private Kind kind;

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, length = 20)
    private Source source;

    @Column(name = "lead_company", nullable = false, length = 120)
    private String leadCompany;

    @Column(name = "contact_name", nullable = false, length = 80)
    private String contactName;

    @Column(name = "email", nullable = false, length = 160)
    private String email;

    @Column(name = "phone", nullable = false, length = 40)
    private String phone;

    @Column(name = "city", nullable = false, length = 60)
    private String city;

    @Column(name = "country", nullable = false, length = 2)
    private String country;

    @Column(name = "interest_categories", nullable = false, columnDefinition = "TEXT")
    private String interestCategories;

    @Column(name = "interest_units", nullable = false)
    private Integer interestUnits;

    @Enumerated(EnumType.STRING)
    @Column(name = "interest_frequency", nullable = false, length = 10)
    private Frequency interestFrequency;

    @Column(name = "message", nullable = false, length = 2000)
    private String message;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status;

    @Column(name = "assigned_at", nullable = false)
    private Instant assignedAt;

    @Column(name = "respond_by", nullable = false)
    private Instant respondBy;

    @Column(name = "responded_at")
    private Instant respondedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "decline_reason", length = 20)
    private DeclineReason declineReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "lost_reason", length = 20)
    private LostReason lostReason;

    @Column(name = "reason_detail", length = 500)
    private String reasonDetail;

    @Column(name = "reseller_id")
    private UUID resellerId;

    @Column(name = "reminder_sent_at")
    private Instant reminderSentAt;

    @Column(name = "overdue_notified_at")
    private Instant overdueNotifiedAt;

    @Column(name = "created_by_user_id", updatable = false)
    private UUID createdByUserId;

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
    public String getNumber() { return number; }
    public void setNumber(String number) { this.number = number; }
    public UUID getCompanyId() { return companyId; }
    public void setCompanyId(UUID companyId) { this.companyId = companyId; }
    public Kind getKind() { return kind; }
    public void setKind(Kind kind) { this.kind = kind; }
    public Source getSource() { return source; }
    public void setSource(Source source) { this.source = source; }
    public String getLeadCompany() { return leadCompany; }
    public void setLeadCompany(String leadCompany) { this.leadCompany = leadCompany; }
    public String getContactName() { return contactName; }
    public void setContactName(String contactName) { this.contactName = contactName; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
    public String getCity() { return city; }
    public void setCity(String city) { this.city = city; }
    public String getCountry() { return country; }
    public void setCountry(String country) { this.country = country; }
    public String getInterestCategories() { return interestCategories; }
    public void setInterestCategories(String interestCategories) { this.interestCategories = interestCategories; }
    public int getInterestUnits() { return interestUnits == null ? 0 : interestUnits; }
    public void setInterestUnits(int interestUnits) { this.interestUnits = interestUnits; }
    public Frequency getInterestFrequency() { return interestFrequency; }
    public void setInterestFrequency(Frequency interestFrequency) { this.interestFrequency = interestFrequency; }
    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getAssignedAt() { return assignedAt; }
    public void setAssignedAt(Instant assignedAt) { this.assignedAt = assignedAt; }
    public Instant getRespondBy() { return respondBy; }
    public void setRespondBy(Instant respondBy) { this.respondBy = respondBy; }
    public Instant getRespondedAt() { return respondedAt; }
    public void setRespondedAt(Instant respondedAt) { this.respondedAt = respondedAt; }
    public DeclineReason getDeclineReason() { return declineReason; }
    public void setDeclineReason(DeclineReason declineReason) { this.declineReason = declineReason; }
    public LostReason getLostReason() { return lostReason; }
    public void setLostReason(LostReason lostReason) { this.lostReason = lostReason; }
    public String getReasonDetail() { return reasonDetail; }
    public void setReasonDetail(String reasonDetail) { this.reasonDetail = reasonDetail; }
    public UUID getResellerId() { return resellerId; }
    public void setResellerId(UUID resellerId) { this.resellerId = resellerId; }
    public Instant getReminderSentAt() { return reminderSentAt; }
    public void setReminderSentAt(Instant reminderSentAt) { this.reminderSentAt = reminderSentAt; }
    public Instant getOverdueNotifiedAt() { return overdueNotifiedAt; }
    public void setOverdueNotifiedAt(Instant overdueNotifiedAt) { this.overdueNotifiedAt = overdueNotifiedAt; }
    public UUID getCreatedByUserId() { return createdByUserId; }
    public void setCreatedByUserId(UUID createdByUserId) { this.createdByUserId = createdByUserId; }
    public Long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
