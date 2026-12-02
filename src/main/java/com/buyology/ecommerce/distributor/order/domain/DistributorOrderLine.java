package com.buyology.ecommerce.distributor.order.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.util.UUID;

/** One priced line of an order: a catalog item or a package, as it was when the order was placed. */
@Entity
@Table(name = "distributor_order_lines")
public class DistributorOrderLine {

    public enum Kind {
        PRODUCT, PACKAGE;

        public String api() { return name().toLowerCase(); }

        public static Kind fromApi(String value) {
            if (value == null) return null;
            try {
                return valueOf(value.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "position", nullable = false)
    private Integer position;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 10)
    private Kind kind;

    @Column(name = "catalog_item_id")
    private UUID catalogItemId;

    @Column(name = "package_id")
    private UUID packageId;

    @Column(name = "sku", nullable = false, length = 140)
    private String sku;

    @Column(name = "name", nullable = false, length = 255)
    private String name;

    @Column(name = "image_url", columnDefinition = "TEXT")
    private String imageUrl;

    @Column(name = "brand", length = 140)
    private String brand;

    @Column(name = "category", length = 140)
    private String category;

    /** Units one item of this line holds: 1 for a product, the package's unit count for a package. */
    @Column(name = "units_per_item", nullable = false)
    private Integer unitsPerItem = 1;

    @Column(name = "quantity", nullable = false)
    private Integer quantity;

    @Column(name = "list_unit_price", nullable = false, precision = 14, scale = 2)
    private BigDecimal listUnitPrice;

    @Column(name = "unit_price", nullable = false, precision = 14, scale = 2)
    private BigDecimal unitPrice;

    @Column(name = "line_total", nullable = false, precision = 14, scale = 2)
    private BigDecimal lineTotal;

    /** Packages: what one package held, as JSON [{sku, name, quantity}]. */
    @Column(name = "contents_json", columnDefinition = "TEXT")
    private String contentsJson;

    /** The allocation this line's units and price came from (V85), or null for a catalog line. */
    @Column(name = "allocation_id")
    private java.util.UUID allocationId;

    /** The accepted quote this line was priced from (V86), or null. */
    @Column(name = "quote_id")
    private java.util.UUID quoteId;

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getOrderId() { return orderId; }
    public void setOrderId(UUID orderId) { this.orderId = orderId; }
    public int getPosition() { return position == null ? 0 : position; }
    public void setPosition(int position) { this.position = position; }
    public Kind getKind() { return kind; }
    public void setKind(Kind kind) { this.kind = kind; }
    public UUID getCatalogItemId() { return catalogItemId; }
    public void setCatalogItemId(UUID catalogItemId) { this.catalogItemId = catalogItemId; }
    public UUID getPackageId() { return packageId; }
    public void setPackageId(UUID packageId) { this.packageId = packageId; }
    public String getSku() { return sku; }
    public void setSku(String sku) { this.sku = sku; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getImageUrl() { return imageUrl; }
    public void setImageUrl(String imageUrl) { this.imageUrl = imageUrl; }
    public String getBrand() { return brand; }
    public void setBrand(String brand) { this.brand = brand; }
    public String getCategory() { return category; }
    public void setCategory(String category) { this.category = category; }
    public int getUnitsPerItem() { return unitsPerItem == null ? 1 : unitsPerItem; }
    public void setUnitsPerItem(int unitsPerItem) { this.unitsPerItem = unitsPerItem; }
    public int getQuantity() { return quantity == null ? 0 : quantity; }
    public void setQuantity(int quantity) { this.quantity = quantity; }
    public BigDecimal getListUnitPrice() { return listUnitPrice; }
    public void setListUnitPrice(BigDecimal listUnitPrice) { this.listUnitPrice = listUnitPrice; }
    public BigDecimal getUnitPrice() { return unitPrice; }
    public void setUnitPrice(BigDecimal unitPrice) { this.unitPrice = unitPrice; }
    public BigDecimal getLineTotal() { return lineTotal; }
    public void setLineTotal(BigDecimal lineTotal) { this.lineTotal = lineTotal; }
    public String getContentsJson() { return contentsJson; }
    public void setContentsJson(String contentsJson) { this.contentsJson = contentsJson; }
    public java.util.UUID getAllocationId() { return allocationId; }
    public void setAllocationId(java.util.UUID allocationId) { this.allocationId = allocationId; }
    public java.util.UUID getQuoteId() { return quoteId; }
    public void setQuoteId(java.util.UUID quoteId) { this.quoteId = quoteId; }

    /** The dashboard's line key: {@code product:<itemId>} or {@code package:<id>}. */
    public String key() {
        return kind.api() + ":" + (kind == Kind.PRODUCT ? catalogItemId : packageId);
    }
}
