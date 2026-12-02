package com.buyology.ecommerce.distributor.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * The local mirror of one ERPNext Item, refreshed by the catalog sync, plus Dithari's own controls on
 * top of it (price override, hidden, minimum order quantity), which a sync never touches.
 */
@Entity
@Table(name = "distributor_catalog_items")
public class DistributorCatalogItem {

    /** Where the price a distributor pays comes from. */
    public enum PriceSource { OVERRIDE, PRICE_LIST, STANDARD_RATE, NONE }

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "item_code", nullable = false, length = 140)
    private String itemCode;

    @Column(name = "name", nullable = false, length = 255)
    private String name;

    @Column(name = "item_group", length = 140)
    private String itemGroup;

    @Column(name = "brand", length = 140)
    private String brand;

    @Column(name = "image_url", columnDefinition = "TEXT")
    private String imageUrl;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Column(name = "stock_uom", length = 40)
    private String stockUom;

    @Column(name = "erp_disabled", nullable = false)
    private Boolean erpDisabled = false;

    /** The rate on the configured ERPNext price list, in {@link #erpPriceCurrency}. */
    @Column(name = "erp_price", precision = 14, scale = 2)
    private BigDecimal erpPrice;

    @Column(name = "erp_price_currency", length = 3)
    private String erpPriceCurrency;

    @Column(name = "standard_rate", precision = 14, scale = 2)
    private BigDecimal standardRate;

    /** ERPNext stock in the distributor warehouses at the last sync, whole units. */
    @Column(name = "erp_stock", nullable = false)
    private Integer erpStock = 0;

    @Column(name = "price_override", precision = 14, scale = 2)
    private BigDecimal priceOverride;

    @Column(name = "hidden", nullable = false)
    private Boolean hidden = false;

    @Column(name = "min_order_qty", nullable = false)
    private Integer minOrderQty = 1;

    /** Not returned by the last complete sync: deleted or renamed in ERPNext. */
    @Column(name = "removed_from_erp", nullable = false)
    private Boolean removedFromErp = false;

    @Column(name = "last_seen_at")
    private Instant lastSeenAt;

    @Column(name = "synced_at")
    private Instant syncedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
        if (erpDisabled == null) erpDisabled = false;
        if (hidden == null) hidden = false;
        if (removedFromErp == null) removedFromErp = false;
        if (erpStock == null) erpStock = 0;
        if (minOrderQty == null || minOrderQty < 1) minOrderQty = 1;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getItemCode() { return itemCode; }
    public void setItemCode(String itemCode) { this.itemCode = itemCode; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getItemGroup() { return itemGroup; }
    public void setItemGroup(String itemGroup) { this.itemGroup = itemGroup; }
    public String getBrand() { return brand; }
    public void setBrand(String brand) { this.brand = brand; }
    public String getImageUrl() { return imageUrl; }
    public void setImageUrl(String imageUrl) { this.imageUrl = imageUrl; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getStockUom() { return stockUom; }
    public void setStockUom(String stockUom) { this.stockUom = stockUom; }
    public boolean isErpDisabled() { return Boolean.TRUE.equals(erpDisabled); }
    public void setErpDisabled(boolean erpDisabled) { this.erpDisabled = erpDisabled; }
    public BigDecimal getErpPrice() { return erpPrice; }
    public void setErpPrice(BigDecimal erpPrice) { this.erpPrice = erpPrice; }
    public String getErpPriceCurrency() { return erpPriceCurrency; }
    public void setErpPriceCurrency(String erpPriceCurrency) { this.erpPriceCurrency = erpPriceCurrency; }
    public BigDecimal getStandardRate() { return standardRate; }
    public void setStandardRate(BigDecimal standardRate) { this.standardRate = standardRate; }
    public int getErpStock() { return erpStock == null ? 0 : erpStock; }
    public void setErpStock(int erpStock) { this.erpStock = erpStock; }
    public BigDecimal getPriceOverride() { return priceOverride; }
    public void setPriceOverride(BigDecimal priceOverride) { this.priceOverride = priceOverride; }
    public boolean isHidden() { return Boolean.TRUE.equals(hidden); }
    public void setHidden(boolean hidden) { this.hidden = hidden; }
    public int getMinOrderQty() { return minOrderQty == null || minOrderQty < 1 ? 1 : minOrderQty; }
    public void setMinOrderQty(int minOrderQty) { this.minOrderQty = minOrderQty; }
    public boolean isRemovedFromErp() { return Boolean.TRUE.equals(removedFromErp); }
    public void setRemovedFromErp(boolean removedFromErp) { this.removedFromErp = removedFromErp; }
    public Instant getLastSeenAt() { return lastSeenAt; }
    public void setLastSeenAt(Instant lastSeenAt) { this.lastSeenAt = lastSeenAt; }
    public Instant getSyncedAt() { return syncedAt; }
    public void setSyncedAt(Instant syncedAt) { this.syncedAt = syncedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
