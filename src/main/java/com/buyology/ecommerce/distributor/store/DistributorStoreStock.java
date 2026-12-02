package com.buyology.ecommerce.distributor.store;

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
 * The units a distributor has received into one listing (StoreProduct) of its region store, one row per
 * listing. Delivered orders add to {@link #unitsReceived}; the "My store" page subtracts what the store's
 * retail orders have sold.
 */
@Entity
@Table(name = "distributor_store_stock")
public class DistributorStoreStock {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "company_id", nullable = false)
    private UUID companyId;

    @Column(name = "store_id", nullable = false)
    private UUID storeId;

    @Column(name = "store_product_id", nullable = false)
    private UUID storeProductId;

    @Column(name = "product_id", nullable = false)
    private UUID productId;

    @Column(name = "item_code", nullable = false, length = 140)
    private String itemCode;

    @Column(name = "name", nullable = false, length = 255)
    private String name;

    @Column(name = "image_url", columnDefinition = "TEXT")
    private String imageUrl;

    @Column(name = "units_received", nullable = false)
    private Integer unitsReceived = 0;

    @Column(name = "first_received_at")
    private Instant firstReceivedAt;

    @Column(name = "last_received_at")
    private Instant lastReceivedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
        if (unitsReceived == null) unitsReceived = 0;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getCompanyId() { return companyId; }
    public void setCompanyId(UUID companyId) { this.companyId = companyId; }
    public UUID getStoreId() { return storeId; }
    public void setStoreId(UUID storeId) { this.storeId = storeId; }
    public UUID getStoreProductId() { return storeProductId; }
    public void setStoreProductId(UUID storeProductId) { this.storeProductId = storeProductId; }
    public UUID getProductId() { return productId; }
    public void setProductId(UUID productId) { this.productId = productId; }
    public String getItemCode() { return itemCode; }
    public void setItemCode(String itemCode) { this.itemCode = itemCode; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getImageUrl() { return imageUrl; }
    public void setImageUrl(String imageUrl) { this.imageUrl = imageUrl; }
    public int getUnitsReceived() { return unitsReceived == null ? 0 : unitsReceived; }
    public void setUnitsReceived(int unitsReceived) { this.unitsReceived = unitsReceived; }
    public Instant getFirstReceivedAt() { return firstReceivedAt; }
    public void setFirstReceivedAt(Instant firstReceivedAt) { this.firstReceivedAt = firstReceivedAt; }
    public Instant getLastReceivedAt() { return lastReceivedAt; }
    public void setLastReceivedAt(Instant lastReceivedAt) { this.lastReceivedAt = lastReceivedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
