package com.buyology.ecommerce.distributor.packages;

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

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * A bundle Dithari offers distributors at one price: ERPNext item codes and quantities. Buyable only while
 * published, inside its window, and while the ERPNext stock covers its lines; optionally limited per
 * distributor and to some companies or countries (both empty = every distributor).
 */
@Entity
@Table(name = "distributor_packages")
public class DistributorPackage {

    public enum Status {
        DRAFT, PUBLISHED, ARCHIVED;

        public String api() { return name().toLowerCase(); }

        public static Status fromApi(String value) {
            if (value == null) return null;
            try {
                return Status.valueOf(value.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "code", nullable = false, length = 40)
    private String code;

    @Column(name = "name", nullable = false, length = 160)
    private String name;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    /** An image uploaded to our object store (private key, signed on read). */
    @Column(name = "image_key", columnDefinition = "TEXT")
    private String imageKey;

    /** Or an image address the admin pasted. */
    @Column(name = "image_url", columnDefinition = "TEXT")
    private String imageUrl;

    @Column(name = "price", nullable = false, precision = 14, scale = 2)
    private BigDecimal price;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency = "USD";

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status = Status.DRAFT;

    @Column(name = "available_from")
    private Instant availableFrom;

    @Column(name = "available_until")
    private Instant availableUntil;

    /** Most packages one distributor may buy in total (all orders that were not cancelled). Null = no limit. */
    @Column(name = "max_per_distributor")
    private Integer maxPerDistributor;

    @Column(name = "featured", nullable = false)
    private Boolean featured = false;

    @Column(name = "warranty_months")
    private Integer warrantyMonths;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "distributor_package_companies", joinColumns = @JoinColumn(name = "package_id"))
    @Column(name = "company_id", nullable = false)
    private Set<UUID> companyIds = new HashSet<>();

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "distributor_package_countries", joinColumns = @JoinColumn(name = "package_id"))
    @Column(name = "country_code", nullable = false, length = 3)
    private Set<String> countryCodes = new HashSet<>();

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
        if (status == null) status = Status.DRAFT;
        if (featured == null) featured = false;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getCode() { return code; }
    public void setCode(String code) { this.code = code; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getImageKey() { return imageKey; }
    public void setImageKey(String imageKey) { this.imageKey = imageKey; }
    public String getImageUrl() { return imageUrl; }
    public void setImageUrl(String imageUrl) { this.imageUrl = imageUrl; }
    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getAvailableFrom() { return availableFrom; }
    public void setAvailableFrom(Instant availableFrom) { this.availableFrom = availableFrom; }
    public Instant getAvailableUntil() { return availableUntil; }
    public void setAvailableUntil(Instant availableUntil) { this.availableUntil = availableUntil; }
    public Integer getMaxPerDistributor() { return maxPerDistributor; }
    public void setMaxPerDistributor(Integer maxPerDistributor) { this.maxPerDistributor = maxPerDistributor; }
    public boolean isFeatured() { return Boolean.TRUE.equals(featured); }
    public void setFeatured(boolean featured) { this.featured = featured; }
    public Integer getWarrantyMonths() { return warrantyMonths; }
    public void setWarrantyMonths(Integer warrantyMonths) { this.warrantyMonths = warrantyMonths; }
    public Set<UUID> getCompanyIds() { return companyIds; }
    public void setCompanyIds(Set<UUID> companyIds) { this.companyIds = companyIds; }
    public Set<String> getCountryCodes() { return countryCodes; }
    public void setCountryCodes(Set<String> countryCodes) { this.countryCodes = countryCodes; }
    public UUID getCreatedBy() { return createdBy; }
    public void setCreatedBy(UUID createdBy) { this.createdBy = createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
