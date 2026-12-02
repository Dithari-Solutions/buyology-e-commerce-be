package com.buyology.ecommerce.distributor.quote;

import com.buyology.ecommerce.distributor.order.domain.DistributorOrderLine;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.util.UUID;

/** One item of a quote, with the price trail: catalog price when asked, target, Dithari's offer, the counter. */
@Entity
@Table(name = "distributor_quote_items")
public class DistributorQuoteItem {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "quote_id", nullable = false, updatable = false)
    private UUID quoteId;

    @Column(name = "position", nullable = false)
    private int position;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 10, updatable = false)
    private DistributorOrderLine.Kind kind;

    @Column(name = "item_id", nullable = false, updatable = false)
    private UUID itemId;

    @Column(name = "sku", nullable = false, length = 140)
    private String sku;

    @Column(name = "name", nullable = false, length = 255)
    private String name;

    @Column(name = "image_url", columnDefinition = "TEXT")
    private String imageUrl;

    @Column(name = "quantity", nullable = false)
    private int quantity;

    @Column(name = "your_unit_price", nullable = false, precision = 14, scale = 2)
    private BigDecimal yourUnitPrice;

    @Column(name = "target_unit_price", precision = 14, scale = 2)
    private BigDecimal targetUnitPrice;

    @Column(name = "offered_unit_price", precision = 14, scale = 2)
    private BigDecimal offeredUnitPrice;

    @Column(name = "counter_unit_price", precision = 14, scale = 2)
    private BigDecimal counterUnitPrice;

    /** The checkout line key of this item: {@code product:<id>} or {@code package:<id>}. */
    public String key() {
        return kind.api() + ":" + itemId;
    }

    public UUID getId() { return id; }
    public UUID getQuoteId() { return quoteId; }
    public void setQuoteId(UUID quoteId) { this.quoteId = quoteId; }
    public int getPosition() { return position; }
    public void setPosition(int position) { this.position = position; }
    public DistributorOrderLine.Kind getKind() { return kind; }
    public void setKind(DistributorOrderLine.Kind kind) { this.kind = kind; }
    public UUID getItemId() { return itemId; }
    public void setItemId(UUID itemId) { this.itemId = itemId; }
    public String getSku() { return sku; }
    public void setSku(String sku) { this.sku = sku; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getImageUrl() { return imageUrl; }
    public void setImageUrl(String imageUrl) { this.imageUrl = imageUrl; }
    public int getQuantity() { return quantity; }
    public void setQuantity(int quantity) { this.quantity = quantity; }
    public BigDecimal getYourUnitPrice() { return yourUnitPrice; }
    public void setYourUnitPrice(BigDecimal yourUnitPrice) { this.yourUnitPrice = yourUnitPrice; }
    public BigDecimal getTargetUnitPrice() { return targetUnitPrice; }
    public void setTargetUnitPrice(BigDecimal targetUnitPrice) { this.targetUnitPrice = targetUnitPrice; }
    public BigDecimal getOfferedUnitPrice() { return offeredUnitPrice; }
    public void setOfferedUnitPrice(BigDecimal offeredUnitPrice) { this.offeredUnitPrice = offeredUnitPrice; }
    public BigDecimal getCounterUnitPrice() { return counterUnitPrice; }
    public void setCounterUnitPrice(BigDecimal counterUnitPrice) { this.counterUnitPrice = counterUnitPrice; }
}
