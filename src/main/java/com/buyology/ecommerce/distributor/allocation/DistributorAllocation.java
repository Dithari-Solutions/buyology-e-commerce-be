package com.buyology.ecommerce.distributor.allocation;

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

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Units of one catalog item Dithari reserved for one distributor at an agreed price until a day. While it is
 * ACTIVE and not past {@link #reservedUntil}, its remaining units are held out of the general catalog stock.
 */
@Entity
@Table(name = "distributor_allocations")
public class DistributorAllocation {

    public enum Status { ACTIVE, EXPIRED }

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "number", nullable = false, length = 30, updatable = false)
    private String number;

    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;

    @Column(name = "catalog_item_id", nullable = false, updatable = false)
    private UUID catalogItemId;

    @Column(name = "item_code", nullable = false, length = 140, updatable = false)
    private String itemCode;

    @Column(name = "name", nullable = false, length = 255)
    private String name;

    @Column(name = "image_url", columnDefinition = "TEXT")
    private String imageUrl;

    @Column(name = "brand", length = 140)
    private String brand;

    @Column(name = "category", length = 140)
    private String category;

    @Column(name = "allocated_units", nullable = false)
    private int allocatedUnits;

    @Column(name = "ordered_units", nullable = false)
    private int orderedUnits;

    @Column(name = "released_units", nullable = false)
    private int releasedUnits;

    @Column(name = "unit_price", nullable = false, precision = 14, scale = 2)
    private BigDecimal unitPrice;

    @Column(name = "list_unit_price", nullable = false, precision = 14, scale = 2)
    private BigDecimal listUnitPrice;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    /** The last day (Dubai) the units are held. */
    @Column(name = "reserved_until", nullable = false)
    private LocalDate reservedUntil;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 10)
    private Status status = Status.ACTIVE;

    @Column(name = "note", length = 500)
    private String note;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "created_by", updatable = false)
    private UUID createdBy;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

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

    /** Units not yet ordered or released. */
    public int remaining() {
        return Math.max(0, allocatedUnits - orderedUnits - releasedUnits);
    }

    /** Still holding units on {@code today} (Dubai): active, not past its day, something left. */
    public boolean holds(LocalDate today) {
        return status == Status.ACTIVE && !reservedUntil.isBefore(today) && remaining() > 0;
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getNumber() { return number; }
    public void setNumber(String number) { this.number = number; }
    public UUID getCompanyId() { return companyId; }
    public void setCompanyId(UUID companyId) { this.companyId = companyId; }
    public UUID getCatalogItemId() { return catalogItemId; }
    public void setCatalogItemId(UUID catalogItemId) { this.catalogItemId = catalogItemId; }
    public String getItemCode() { return itemCode; }
    public void setItemCode(String itemCode) { this.itemCode = itemCode; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getImageUrl() { return imageUrl; }
    public void setImageUrl(String imageUrl) { this.imageUrl = imageUrl; }
    public String getBrand() { return brand; }
    public void setBrand(String brand) { this.brand = brand; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public int getAllocatedUnits() { return allocatedUnits; }
    public void setAllocatedUnits(int allocatedUnits) { this.allocatedUnits = allocatedUnits; }
    public int getOrderedUnits() { return orderedUnits; }
    public void setOrderedUnits(int orderedUnits) { this.orderedUnits = orderedUnits; }
    public int getReleasedUnits() { return releasedUnits; }
    public void setReleasedUnits(int releasedUnits) { this.releasedUnits = releasedUnits; }
    public BigDecimal getUnitPrice() { return unitPrice; }
    public void setUnitPrice(BigDecimal unitPrice) { this.unitPrice = unitPrice; }
    public BigDecimal getListUnitPrice() { return listUnitPrice; }
    public void setListUnitPrice(BigDecimal listUnitPrice) { this.listUnitPrice = listUnitPrice; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public LocalDate getReservedUntil() { return reservedUntil; }
    public void setReservedUntil(LocalDate reservedUntil) { this.reservedUntil = reservedUntil; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public String getNote() { return note; }
    public void setNote(String note) { this.note = note; }
    public Instant getEndedAt() { return endedAt; }
    public void setEndedAt(Instant endedAt) { this.endedAt = endedAt; }
    public UUID getCreatedBy() { return createdBy; }
    public void setCreatedBy(UUID createdBy) { this.createdBy = createdBy; }
    public long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
