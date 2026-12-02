package com.buyology.ecommerce.distributor.target;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** A settled quarter: the figures at settlement and the credit note that paid the rebate. Never changed. */
@Entity
@Table(name = "distributor_rebate_payouts")
public class RebatePayout {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;

    @Column(name = "quarter", nullable = false, length = 7, updatable = false)
    private String quarter;

    @Column(name = "purchases", nullable = false, precision = 14, scale = 2, updatable = false)
    private BigDecimal purchases;

    @Column(name = "achievement_percent", nullable = false, precision = 7, scale = 1, updatable = false)
    private BigDecimal achievementPercent;

    @Column(name = "rate_percent", nullable = false, precision = 5, scale = 2, updatable = false)
    private BigDecimal ratePercent;

    @Column(name = "amount", nullable = false, precision = 14, scale = 2, updatable = false)
    private BigDecimal amount;

    @Column(name = "credit_note_number", nullable = false, length = 30, updatable = false)
    private String creditNoteNumber;

    @Column(name = "paid_at", nullable = false, updatable = false)
    private Instant paidAt;

    @Column(name = "paid_by_user_id", updatable = false)
    private UUID paidByUserId;

    @Column(name = "paid_by_name", nullable = false, length = 160, updatable = false)
    private String paidByName;

    public UUID getId() { return id; }
    public UUID getCompanyId() { return companyId; }
    public void setCompanyId(UUID companyId) { this.companyId = companyId; }
    public String getQuarter() { return quarter; }
    public void setQuarter(String quarter) { this.quarter = quarter; }
    public BigDecimal getPurchases() { return purchases; }
    public void setPurchases(BigDecimal purchases) { this.purchases = purchases; }
    public BigDecimal getAchievementPercent() { return achievementPercent; }
    public void setAchievementPercent(BigDecimal achievementPercent) { this.achievementPercent = achievementPercent; }
    public BigDecimal getRatePercent() { return ratePercent; }
    public void setRatePercent(BigDecimal ratePercent) { this.ratePercent = ratePercent; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public String getCreditNoteNumber() { return creditNoteNumber; }
    public void setCreditNoteNumber(String creditNoteNumber) { this.creditNoteNumber = creditNoteNumber; }
    public Instant getPaidAt() { return paidAt; }
    public void setPaidAt(Instant paidAt) { this.paidAt = paidAt; }
    public UUID getPaidByUserId() { return paidByUserId; }
    public void setPaidByUserId(UUID paidByUserId) { this.paidByUserId = paidByUserId; }
    public String getPaidByName() { return paidByName; }
    public void setPaidByName(String paidByName) { this.paidByName = paidByName; }
}
