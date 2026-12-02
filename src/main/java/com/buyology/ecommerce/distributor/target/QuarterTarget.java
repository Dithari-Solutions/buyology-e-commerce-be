package com.buyology.ecommerce.distributor.target;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A distributor's purchase target for one quarter, in the buying currency before VAT and delivery: overall, and per
 * ERPNext item group ({"Laptops": 12000}). {@code closingTotal}/{@code closingCategoriesJson} are Dithari's closing
 * statement for a quarter older than the order history; when set they replace the count from orders.
 */
@Entity
@Table(name = "distributor_quarter_targets")
public class QuarterTarget {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;

    @Column(name = "quarter", nullable = false, length = 7, updatable = false)
    private String quarter;

    @Column(name = "total", nullable = false, precision = 14, scale = 2)
    private BigDecimal total;

    @Column(name = "categories_json", nullable = false, columnDefinition = "TEXT")
    private String categoriesJson;

    @Column(name = "closing_total", precision = 14, scale = 2)
    private BigDecimal closingTotal;

    @Column(name = "closing_categories_json", columnDefinition = "TEXT")
    private String closingCategoriesJson;

    @Column(name = "updated_by_name", nullable = false, length = 160)
    private String updatedByName;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) createdAt = now;
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getCompanyId() { return companyId; }
    public void setCompanyId(UUID companyId) { this.companyId = companyId; }
    public String getQuarter() { return quarter; }
    public void setQuarter(String quarter) { this.quarter = quarter; }
    public BigDecimal getTotal() { return total; }
    public void setTotal(BigDecimal total) { this.total = total; }
    public String getCategoriesJson() { return categoriesJson; }
    public void setCategoriesJson(String categoriesJson) { this.categoriesJson = categoriesJson; }
    public BigDecimal getClosingTotal() { return closingTotal; }
    public void setClosingTotal(BigDecimal closingTotal) { this.closingTotal = closingTotal; }
    public String getClosingCategoriesJson() { return closingCategoriesJson; }
    public void setClosingCategoriesJson(String closingCategoriesJson) { this.closingCategoriesJson = closingCategoriesJson; }
    public String getUpdatedByName() { return updatedByName; }
    public void setUpdatedByName(String updatedByName) { this.updatedByName = updatedByName; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
