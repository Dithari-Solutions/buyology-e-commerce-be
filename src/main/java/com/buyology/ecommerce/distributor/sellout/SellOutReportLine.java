package com.buyology.ecommerce.distributor.sellout;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

/** One submitted line: a SKU, the units sold in the month, month-end stock, and the reseller it went to (or none). */
@Entity
@Table(name = "distributor_sell_out_lines")
public class SellOutReportLine {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "report_id", nullable = false, updatable = false)
    private UUID reportId;

    @Column(name = "position", nullable = false)
    private Integer position;

    @Column(name = "sku", nullable = false, length = 140)
    private String sku;

    @Column(name = "units_sold", nullable = false)
    private Integer unitsSold;

    @Column(name = "units_on_hand", nullable = false)
    private Integer unitsOnHand;

    @Column(name = "reseller_id")
    private UUID resellerId;

    public SellOutReportLine() {
    }

    public SellOutReportLine(UUID reportId, int position, String sku, int unitsSold, int unitsOnHand, UUID resellerId) {
        this.reportId = reportId;
        this.position = position;
        this.sku = sku;
        this.unitsSold = unitsSold;
        this.unitsOnHand = unitsOnHand;
        this.resellerId = resellerId;
    }

    public UUID getId() { return id; }
    public UUID getReportId() { return reportId; }
    public int getPosition() { return position == null ? 0 : position; }
    public String getSku() { return sku; }
    public int getUnitsSold() { return unitsSold == null ? 0 : unitsSold; }
    public int getUnitsOnHand() { return unitsOnHand == null ? 0 : unitsOnHand; }
    public UUID getResellerId() { return resellerId; }
}
