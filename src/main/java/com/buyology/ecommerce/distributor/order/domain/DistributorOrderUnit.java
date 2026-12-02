package com.buyology.ecommerce.distributor.order.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * An order's units per ERPNext item code, with packages opened up into their items. One row per code.
 * It is what the stock reservation counts, what the delivered push adds to the region store and what
 * the Sales Order lists. {@code rate} is the net price per unit, with a package's price spread over its
 * items in proportion to their catalog value.
 */
@Entity
@Table(name = "distributor_order_units")
public class DistributorOrderUnit {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "item_code", nullable = false, length = 140)
    private String itemCode;

    @Column(name = "item_name", nullable = false, length = 255)
    private String itemName;

    @Column(name = "units", nullable = false)
    private Integer units;

    @Column(name = "rate", nullable = false, precision = 14, scale = 2)
    private BigDecimal rate;

    public DistributorOrderUnit() {
    }

    public DistributorOrderUnit(UUID orderId, String itemCode, String itemName, int units, BigDecimal rate) {
        this.orderId = orderId;
        this.itemCode = itemCode;
        this.itemName = itemName;
        this.units = units;
        this.rate = rate;
    }

    public UUID getId() { return id; }
    public UUID getOrderId() { return orderId; }
    public void setOrderId(UUID orderId) { this.orderId = orderId; }
    public String getItemCode() { return itemCode; }
    public void setItemCode(String itemCode) { this.itemCode = itemCode; }
    public String getItemName() { return itemName; }
    public void setItemName(String itemName) { this.itemName = itemName; }
    public int getUnits() { return units == null ? 0 : units; }
    public void setUnits(int units) { this.units = units; }
    public BigDecimal getRate() { return rate; }
    public void setRate(BigDecimal rate) { this.rate = rate; }
}
