package com.buyology.ecommerce.distributor.company.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A distributor: a company Dithari signed up for one region (one country). It buys stock from Dithari
 * through the distributor dashboard and sells it on the regional store it is linked to.
 */
@Entity
@Table(name = "distributor_companies")
public class DistributorCompany {

    public enum Status { ACTIVE, SUSPENDED }

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "name", nullable = false, length = 200)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status = Status.ACTIVE;

    @Column(name = "country_id", nullable = false)
    private UUID countryId;

    /** The regional store its stock is sold through; null until one is linked. */
    @Column(name = "store_id")
    private UUID storeId;

    @Column(name = "trade_license_number", length = 80)
    private String tradeLicenseNumber;

    @Column(name = "trade_license_expiry")
    private LocalDate tradeLicenseExpiry;

    @Column(name = "tax_id", length = 80)
    private String taxId;

    @Column(name = "contact_name", nullable = false, length = 160)
    private String contactName;

    @Column(name = "contact_email", nullable = false, length = 255)
    private String contactEmail;

    @Column(name = "contact_phone", length = 40)
    private String contactPhone;

    @Column(name = "address_line1", length = 120)
    private String addressLine1;

    @Column(name = "address_line2", length = 120)
    private String addressLine2;

    @Column(name = "address_city", length = 80)
    private String addressCity;

    @Column(name = "address_region", length = 80)
    private String addressRegion;

    @Column(name = "address_postal_code", length = 20)
    private String addressPostalCode;

    @Column(name = "address_country", length = 80)
    private String addressCountry;

    /** Most that may be owed on account at once, in {@link #currency}. 0 = no buying on account. */
    @Column(name = "credit_limit", nullable = false, precision = 14, scale = 2)
    private BigDecimal creditLimit = BigDecimal.ZERO;

    /** Days an on-account invoice gives to pay (net 30 by default). */
    @Column(name = "payment_term_days", nullable = false)
    private Integer paymentTermDays = 30;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency = "USD";

    /** The ERPNext Customer its Sales Orders are raised for. Blank = found or created by name. */
    @Column(name = "erp_customer", length = 140)
    private String erpCustomer;

    /** What a carrier delivering to the company should know (V89); the owner edits it in the dashboard. */
    @Column(name = "delivery_notes", length = 500)
    private String deliveryNotes;

    @Column(name = "created_by")
    private UUID createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
        if (status == null) status = Status.ACTIVE;
        if (creditLimit == null) creditLimit = BigDecimal.ZERO;
        if (paymentTermDays == null) paymentTermDays = 30;
        if (currency == null) currency = "USD";
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public boolean isActive() { return status == Status.ACTIVE; }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public UUID getCountryId() { return countryId; }
    public void setCountryId(UUID countryId) { this.countryId = countryId; }
    public UUID getStoreId() { return storeId; }
    public void setStoreId(UUID storeId) { this.storeId = storeId; }
    public String getTradeLicenseNumber() { return tradeLicenseNumber; }
    public void setTradeLicenseNumber(String tradeLicenseNumber) { this.tradeLicenseNumber = tradeLicenseNumber; }
    public LocalDate getTradeLicenseExpiry() { return tradeLicenseExpiry; }
    public void setTradeLicenseExpiry(LocalDate tradeLicenseExpiry) { this.tradeLicenseExpiry = tradeLicenseExpiry; }
    public String getTaxId() { return taxId; }
    public void setTaxId(String taxId) { this.taxId = taxId; }
    public String getContactName() { return contactName; }
    public void setContactName(String contactName) { this.contactName = contactName; }
    public String getContactEmail() { return contactEmail; }
    public void setContactEmail(String contactEmail) { this.contactEmail = contactEmail; }
    public String getContactPhone() { return contactPhone; }
    public void setContactPhone(String contactPhone) { this.contactPhone = contactPhone; }
    public String getAddressLine1() { return addressLine1; }
    public void setAddressLine1(String addressLine1) { this.addressLine1 = addressLine1; }
    public String getAddressLine2() { return addressLine2; }
    public void setAddressLine2(String addressLine2) { this.addressLine2 = addressLine2; }
    public String getAddressCity() { return addressCity; }
    public void setAddressCity(String addressCity) { this.addressCity = addressCity; }
    public String getAddressRegion() { return addressRegion; }
    public void setAddressRegion(String addressRegion) { this.addressRegion = addressRegion; }
    public String getAddressPostalCode() { return addressPostalCode; }
    public void setAddressPostalCode(String addressPostalCode) { this.addressPostalCode = addressPostalCode; }
    public String getAddressCountry() { return addressCountry; }
    public void setAddressCountry(String addressCountry) { this.addressCountry = addressCountry; }
    public BigDecimal getCreditLimit() { return creditLimit; }
    public void setCreditLimit(BigDecimal creditLimit) { this.creditLimit = creditLimit; }
    public Integer getPaymentTermDays() { return paymentTermDays; }
    public void setPaymentTermDays(Integer paymentTermDays) { this.paymentTermDays = paymentTermDays; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public String getErpCustomer() { return erpCustomer; }
    public void setErpCustomer(String erpCustomer) { this.erpCustomer = erpCustomer; }
    public String getDeliveryNotes() { return deliveryNotes; }
    public void setDeliveryNotes(String deliveryNotes) { this.deliveryNotes = deliveryNotes; }
    public UUID getCreatedBy() { return createdBy; }
    public void setCreatedBy(UUID createdBy) { this.createdBy = createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
