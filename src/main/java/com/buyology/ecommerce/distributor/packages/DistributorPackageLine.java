package com.buyology.ecommerce.distributor.packages;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

/** One line of a package: an ERPNext item code and how many units one package holds. */
@Entity
@Table(name = "distributor_package_lines")
public class DistributorPackageLine {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "package_id", nullable = false)
    private UUID packageId;

    @Column(name = "item_code", nullable = false, length = 140)
    private String itemCode;

    @Column(name = "quantity", nullable = false)
    private Integer quantity;

    @Column(name = "position", nullable = false)
    private Integer position = 0;

    public DistributorPackageLine() {
    }

    public DistributorPackageLine(UUID packageId, String itemCode, int quantity, int position) {
        this.packageId = packageId;
        this.itemCode = itemCode;
        this.quantity = quantity;
        this.position = position;
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public UUID getPackageId() { return packageId; }
    public void setPackageId(UUID packageId) { this.packageId = packageId; }
    public String getItemCode() { return itemCode; }
    public void setItemCode(String itemCode) { this.itemCode = itemCode; }
    public int getQuantity() { return quantity == null ? 0 : quantity; }
    public void setQuantity(int quantity) { this.quantity = quantity; }
    public int getPosition() { return position == null ? 0 : position; }
    public void setPosition(int position) { this.position = position; }
}
