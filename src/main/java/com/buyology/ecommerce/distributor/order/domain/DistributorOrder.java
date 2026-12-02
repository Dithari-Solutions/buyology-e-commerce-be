package com.buyology.ecommerce.distributor.order.domain;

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
 * A distributor's purchase from Dithari. Prices, the customer, the billing and the ship-to address are
 * snapshots taken when the order was placed, so later edits to the catalog, the company or a warehouse
 * never change an order that exists.
 */
@Entity
@Table(name = "distributor_orders")
public class DistributorOrder {

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "number", nullable = false, length = 30, updatable = false)
    private String number;

    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;

    @Column(name = "placed_by_member_id", nullable = false)
    private UUID placedByMemberId;

    @Column(name = "placed_by_name", nullable = false, length = 160)
    private String placedByName;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private DistributorOrderStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_method", nullable = false, length = 20)
    private DistributorPaymentMethod paymentMethod;

    @Column(name = "purchase_order", nullable = false, length = 40)
    private String purchaseOrder;

    @Column(name = "notes", length = 500)
    private String notes;

    @Enumerated(EnumType.STRING)
    @Column(name = "incoterm", nullable = false, length = 3)
    private Incoterm incoterm;

    @Enumerated(EnumType.STRING)
    @Column(name = "delivery_option", nullable = false, length = 20)
    private DeliveryOption deliveryOption;

    @Column(name = "ship_to_warehouse_id")
    private UUID shipToWarehouseId;

    @Column(name = "ship_to_name", length = 80)
    private String shipToName;

    @Column(name = "ship_to_code", length = 16)
    private String shipToCode;

    @Column(name = "ship_to_contact_name", length = 80)
    private String shipToContactName;

    @Column(name = "ship_to_contact_phone", length = 20)
    private String shipToContactPhone;

    @Column(name = "ship_to_receiving_hours", length = 80)
    private String shipToReceivingHours;

    @Column(name = "ship_line1", length = 120)
    private String shipLine1;

    @Column(name = "ship_line2", length = 120)
    private String shipLine2;

    @Column(name = "ship_city", length = 80)
    private String shipCity;

    @Column(name = "ship_region", length = 80)
    private String shipRegion;

    @Column(name = "ship_postal_code", length = 20)
    private String shipPostalCode;

    @Column(name = "ship_country", length = 80)
    private String shipCountry;

    @Column(name = "customer_company_name", nullable = false, length = 200)
    private String customerCompanyName;

    @Column(name = "customer_contact_name", length = 160)
    private String customerContactName;

    @Column(name = "customer_email", length = 255)
    private String customerEmail;

    @Column(name = "customer_phone", length = 40)
    private String customerPhone;

    @Column(name = "customer_tax_id", length = 80)
    private String customerTaxId;

    @Column(name = "bill_line1", length = 120)
    private String billLine1;

    @Column(name = "bill_line2", length = 120)
    private String billLine2;

    @Column(name = "bill_city", length = 80)
    private String billCity;

    @Column(name = "bill_region", length = 80)
    private String billRegion;

    @Column(name = "bill_postal_code", length = 20)
    private String billPostalCode;

    @Column(name = "bill_country", length = 80)
    private String billCountry;

    @Column(name = "requested_delivery_date")
    private LocalDate requestedDeliveryDate;

    @Column(name = "allow_partial_shipments", nullable = false)
    private Boolean allowPartialShipments = false;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "subtotal", nullable = false, precision = 14, scale = 2)
    private BigDecimal subtotal;

    @Column(name = "shipping", nullable = false, precision = 14, scale = 2)
    private BigDecimal shipping;

    /** VAT rate in percent (5.00 = 5%). */
    @Column(name = "vat_rate", nullable = false, precision = 5, scale = 2)
    private BigDecimal vatRate;

    @Column(name = "vat", nullable = false, precision = 14, scale = 2)
    private BigDecimal vat;

    @Column(name = "total", nullable = false, precision = 14, scale = 2)
    private BigDecimal total;

    @Column(name = "approval_request_id")
    private UUID approvalRequestId;

    @Column(name = "approved_by_member_id")
    private UUID approvedByMemberId;

    @Column(name = "approved_by_name", length = 160)
    private String approvedByName;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(name = "cancel_reason", length = 500)
    private String cancelReason;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "placed_at")
    private Instant placedAt;

    @Column(name = "processing_at")
    private Instant processingAt;

    @Column(name = "shipped_at")
    private Instant shippedAt;

    @Column(name = "delivered_at")
    private Instant deliveredAt;

    /** Set once the delivered units were added to the region store; makes the push exactly-once. */
    @Column(name = "stock_pushed_at")
    private Instant stockPushedAt;

    @Column(name = "stock_push_error", length = 1000)
    private String stockPushError;

    @Column(name = "erp_sales_order", length = 140)
    private String erpSalesOrder;

    @Column(name = "erp_synced_at")
    private Instant erpSyncedAt;

    @Column(name = "erp_sync_error", length = 1000)
    private String erpSyncError;

    /** The accepted quote this order was placed from (V86), or null. */
    @Column(name = "quote_id")
    private java.util.UUID quoteId;

    /** When the unpaid-transfer reminder was sent (V89): one reminder per order. */
    @Column(name = "unpaid_reminder_sent_at")
    private java.time.Instant unpaidReminderSentAt;

    /** Two admins (or the payment webhook and an admin) moving one order at once: the second loses. */
    @Version
    @Column(name = "version", nullable = false)
    private Long version = 0L;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
        if (allowPartialShipments == null) allowPartialShipments = false;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getNumber() { return number; }
    public void setNumber(String number) { this.number = number; }
    public UUID getCompanyId() { return companyId; }
    public void setCompanyId(UUID companyId) { this.companyId = companyId; }
    public UUID getPlacedByMemberId() { return placedByMemberId; }
    public void setPlacedByMemberId(UUID placedByMemberId) { this.placedByMemberId = placedByMemberId; }
    public String getPlacedByName() { return placedByName; }
    public void setPlacedByName(String placedByName) { this.placedByName = placedByName; }
    public DistributorOrderStatus getStatus() { return status; }
    public void setStatus(DistributorOrderStatus status) { this.status = status; }
    public DistributorPaymentMethod getPaymentMethod() { return paymentMethod; }
    public void setPaymentMethod(DistributorPaymentMethod paymentMethod) { this.paymentMethod = paymentMethod; }
    public String getPurchaseOrder() { return purchaseOrder; }
    public void setPurchaseOrder(String purchaseOrder) { this.purchaseOrder = purchaseOrder; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }
    public Incoterm getIncoterm() { return incoterm; }
    public void setIncoterm(Incoterm incoterm) { this.incoterm = incoterm; }
    public DeliveryOption getDeliveryOption() { return deliveryOption; }
    public void setDeliveryOption(DeliveryOption deliveryOption) { this.deliveryOption = deliveryOption; }
    public UUID getShipToWarehouseId() { return shipToWarehouseId; }
    public void setShipToWarehouseId(UUID shipToWarehouseId) { this.shipToWarehouseId = shipToWarehouseId; }
    public String getShipToName() { return shipToName; }
    public void setShipToName(String shipToName) { this.shipToName = shipToName; }
    public String getShipToCode() { return shipToCode; }
    public void setShipToCode(String shipToCode) { this.shipToCode = shipToCode; }
    public String getShipToContactName() { return shipToContactName; }
    public void setShipToContactName(String shipToContactName) { this.shipToContactName = shipToContactName; }
    public String getShipToContactPhone() { return shipToContactPhone; }
    public void setShipToContactPhone(String shipToContactPhone) { this.shipToContactPhone = shipToContactPhone; }
    public String getShipToReceivingHours() { return shipToReceivingHours; }
    public void setShipToReceivingHours(String shipToReceivingHours) { this.shipToReceivingHours = shipToReceivingHours; }
    public String getShipLine1() { return shipLine1; }
    public void setShipLine1(String shipLine1) { this.shipLine1 = shipLine1; }
    public String getShipLine2() { return shipLine2; }
    public void setShipLine2(String shipLine2) { this.shipLine2 = shipLine2; }
    public String getShipCity() { return shipCity; }
    public void setShipCity(String shipCity) { this.shipCity = shipCity; }
    public String getShipRegion() { return shipRegion; }
    public void setShipRegion(String shipRegion) { this.shipRegion = shipRegion; }
    public String getShipPostalCode() { return shipPostalCode; }
    public void setShipPostalCode(String shipPostalCode) { this.shipPostalCode = shipPostalCode; }
    public String getShipCountry() { return shipCountry; }
    public void setShipCountry(String shipCountry) { this.shipCountry = shipCountry; }
    public String getCustomerCompanyName() { return customerCompanyName; }
    public void setCustomerCompanyName(String customerCompanyName) { this.customerCompanyName = customerCompanyName; }
    public String getCustomerContactName() { return customerContactName; }
    public void setCustomerContactName(String customerContactName) { this.customerContactName = customerContactName; }
    public String getCustomerEmail() { return customerEmail; }
    public void setCustomerEmail(String customerEmail) { this.customerEmail = customerEmail; }
    public String getCustomerPhone() { return customerPhone; }
    public void setCustomerPhone(String customerPhone) { this.customerPhone = customerPhone; }
    public String getCustomerTaxId() { return customerTaxId; }
    public void setCustomerTaxId(String customerTaxId) { this.customerTaxId = customerTaxId; }
    public String getBillLine1() { return billLine1; }
    public void setBillLine1(String billLine1) { this.billLine1 = billLine1; }
    public String getBillLine2() { return billLine2; }
    public void setBillLine2(String billLine2) { this.billLine2 = billLine2; }
    public String getBillCity() { return billCity; }
    public void setBillCity(String billCity) { this.billCity = billCity; }
    public String getBillRegion() { return billRegion; }
    public void setBillRegion(String billRegion) { this.billRegion = billRegion; }
    public String getBillPostalCode() { return billPostalCode; }
    public void setBillPostalCode(String billPostalCode) { this.billPostalCode = billPostalCode; }
    public String getBillCountry() { return billCountry; }
    public void setBillCountry(String billCountry) { this.billCountry = billCountry; }
    public LocalDate getRequestedDeliveryDate() { return requestedDeliveryDate; }
    public void setRequestedDeliveryDate(LocalDate requestedDeliveryDate) { this.requestedDeliveryDate = requestedDeliveryDate; }
    public boolean isAllowPartialShipments() { return Boolean.TRUE.equals(allowPartialShipments); }
    public void setAllowPartialShipments(boolean allowPartialShipments) { this.allowPartialShipments = allowPartialShipments; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public BigDecimal getSubtotal() { return subtotal; }
    public void setSubtotal(BigDecimal subtotal) { this.subtotal = subtotal; }
    public BigDecimal getShipping() { return shipping; }
    public void setShipping(BigDecimal shipping) { this.shipping = shipping; }
    public BigDecimal getVatRate() { return vatRate; }
    public void setVatRate(BigDecimal vatRate) { this.vatRate = vatRate; }
    public BigDecimal getVat() { return vat; }
    public void setVat(BigDecimal vat) { this.vat = vat; }
    public BigDecimal getTotal() { return total; }
    public void setTotal(BigDecimal total) { this.total = total; }
    public UUID getApprovalRequestId() { return approvalRequestId; }
    public void setApprovalRequestId(UUID approvalRequestId) { this.approvalRequestId = approvalRequestId; }
    public UUID getApprovedByMemberId() { return approvedByMemberId; }
    public void setApprovedByMemberId(UUID approvedByMemberId) { this.approvedByMemberId = approvedByMemberId; }
    public String getApprovedByName() { return approvedByName; }
    public void setApprovedByName(String approvedByName) { this.approvedByName = approvedByName; }
    public Instant getApprovedAt() { return approvedAt; }
    public void setApprovedAt(Instant approvedAt) { this.approvedAt = approvedAt; }
    public String getCancelReason() { return cancelReason; }
    public void setCancelReason(String cancelReason) { this.cancelReason = cancelReason; }
    public Instant getCancelledAt() { return cancelledAt; }
    public void setCancelledAt(Instant cancelledAt) { this.cancelledAt = cancelledAt; }
    public Instant getPlacedAt() { return placedAt; }
    public void setPlacedAt(Instant placedAt) { this.placedAt = placedAt; }
    public Instant getProcessingAt() { return processingAt; }
    public void setProcessingAt(Instant processingAt) { this.processingAt = processingAt; }
    public Instant getShippedAt() { return shippedAt; }
    public void setShippedAt(Instant shippedAt) { this.shippedAt = shippedAt; }
    public Instant getDeliveredAt() { return deliveredAt; }
    public void setDeliveredAt(Instant deliveredAt) { this.deliveredAt = deliveredAt; }
    public Instant getStockPushedAt() { return stockPushedAt; }
    public void setStockPushedAt(Instant stockPushedAt) { this.stockPushedAt = stockPushedAt; }
    public String getStockPushError() { return stockPushError; }
    public void setStockPushError(String stockPushError) { this.stockPushError = stockPushError; }
    public String getErpSalesOrder() { return erpSalesOrder; }
    public void setErpSalesOrder(String erpSalesOrder) { this.erpSalesOrder = erpSalesOrder; }
    public Instant getErpSyncedAt() { return erpSyncedAt; }
    public void setErpSyncedAt(Instant erpSyncedAt) { this.erpSyncedAt = erpSyncedAt; }
    public String getErpSyncError() { return erpSyncError; }
    public void setErpSyncError(String erpSyncError) { this.erpSyncError = erpSyncError; }
    public java.util.UUID getQuoteId() { return quoteId; }
    public void setQuoteId(java.util.UUID quoteId) { this.quoteId = quoteId; }
    public java.time.Instant getUnpaidReminderSentAt() { return unpaidReminderSentAt; }
    public void setUnpaidReminderSentAt(java.time.Instant unpaidReminderSentAt) { this.unpaidReminderSentAt = unpaidReminderSentAt; }
    public Long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
