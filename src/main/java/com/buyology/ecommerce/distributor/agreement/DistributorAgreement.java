package com.buyology.ecommerce.distributor.agreement;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A distributor's agreement with Dithari, as Dithari records it: number, territory (alpha-2 codes), exclusivity
 * per category, authorised brands and categories, term and renewal, annual commitment and contacts. Payment terms
 * are the company's credit terms (shown beside it), so they always match checkout.
 */
@Entity
@Table(name = "distributor_agreements")
public class DistributorAgreement {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;

    @Column(name = "number", nullable = false, length = 40)
    private String number;

    @Column(name = "signed_at")
    private Instant signedAt;

    @Column(name = "signed_file_id")
    private UUID signedFileId;

    @Column(name = "territory_json", nullable = false, columnDefinition = "TEXT")
    private String territoryJson;

    @Column(name = "exclusivity_json", nullable = false, columnDefinition = "TEXT")
    private String exclusivityJson;

    @Column(name = "brands_json", nullable = false, columnDefinition = "TEXT")
    private String brandsJson;

    @Column(name = "categories_json", nullable = false, columnDefinition = "TEXT")
    private String categoriesJson;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    @Column(name = "end_date", nullable = false)
    private LocalDate endDate;

    @Column(name = "renewal_term_months", nullable = false)
    private Integer renewalTermMonths;

    @Column(name = "notice_days", nullable = false)
    private Integer noticeDays;

    @Column(name = "annual_commitment", nullable = false, precision = 14, scale = 2)
    private BigDecimal annualCommitment;

    @Column(name = "payment_terms_note", length = 500)
    private String paymentTermsNote;

    @Column(name = "contacts_json", nullable = false, columnDefinition = "TEXT")
    private String contactsJson;

    @Column(name = "updated_by_name", nullable = false, length = 160)
    private String updatedByName;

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
    public String getNumber() { return number; }
    public void setNumber(String number) { this.number = number; }
    public Instant getSignedAt() { return signedAt; }
    public void setSignedAt(Instant signedAt) { this.signedAt = signedAt; }
    public UUID getSignedFileId() { return signedFileId; }
    public void setSignedFileId(UUID signedFileId) { this.signedFileId = signedFileId; }
    public String getTerritoryJson() { return territoryJson; }
    public void setTerritoryJson(String territoryJson) { this.territoryJson = territoryJson; }
    public String getExclusivityJson() { return exclusivityJson; }
    public void setExclusivityJson(String exclusivityJson) { this.exclusivityJson = exclusivityJson; }
    public String getBrandsJson() { return brandsJson; }
    public void setBrandsJson(String brandsJson) { this.brandsJson = brandsJson; }
    public String getCategoriesJson() { return categoriesJson; }
    public void setCategoriesJson(String categoriesJson) { this.categoriesJson = categoriesJson; }
    public LocalDate getStartDate() { return startDate; }
    public void setStartDate(LocalDate startDate) { this.startDate = startDate; }
    public LocalDate getEndDate() { return endDate; }
    public void setEndDate(LocalDate endDate) { this.endDate = endDate; }
    public int getRenewalTermMonths() { return renewalTermMonths == null ? 0 : renewalTermMonths; }
    public void setRenewalTermMonths(int renewalTermMonths) { this.renewalTermMonths = renewalTermMonths; }
    public int getNoticeDays() { return noticeDays == null ? 0 : noticeDays; }
    public void setNoticeDays(int noticeDays) { this.noticeDays = noticeDays; }
    public BigDecimal getAnnualCommitment() { return annualCommitment; }
    public void setAnnualCommitment(BigDecimal annualCommitment) { this.annualCommitment = annualCommitment; }
    public String getPaymentTermsNote() { return paymentTermsNote; }
    public void setPaymentTermsNote(String paymentTermsNote) { this.paymentTermsNote = paymentTermsNote; }
    public String getContactsJson() { return contactsJson; }
    public void setContactsJson(String contactsJson) { this.contactsJson = contactsJson; }
    public String getUpdatedByName() { return updatedByName; }
    public void setUpdatedByName(String updatedByName) { this.updatedByName = updatedByName; }
    public Long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
