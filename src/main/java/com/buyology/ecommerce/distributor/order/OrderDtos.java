package com.buyology.ecommerce.distributor.order;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * JSON shapes of checkout, orders and approvals. Field names and enum values follow the distributor
 * dashboard's {@code src/lib/orders/types.ts} and {@code src/lib/approvals/types.ts}.
 */
public final class OrderDtos {

    private OrderDtos() {
    }

    // ── input ───────────────────────────────────────────────────────────────────

    /**
     * One cart line. Prices a client sends are ignored, so they are not even read. {@code allocationId} ("AL-…" or
     * its UUID) draws the line from an allocation: its agreed price, its reserved units (checkpoint 2).
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CheckoutLineInput(String kind, UUID itemId, Integer quantity, String key, String allocationId) {
        public CheckoutLineInput(String kind, UUID itemId, Integer quantity, String key) {
            this(kind, itemId, quantity, key, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ShipToInput(UUID warehouseId) {}

    /**
     * The checkout the dashboard posts. customer, billingAddress, shippingAddress and totals are ignored
     * when sent: they come from the company record, the warehouse and the server's own pricing.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CheckoutInput(
            List<CheckoutLineInput> lines,
            String deliveryOption,
            String purchaseOrder,
            String notes,
            String incoterm,
            ShipToInput shipTo,
            String requestedDeliveryDate,
            Boolean allowPartialShipments,
            String paymentMethod) {}

    public record CancelInput(String reason) {}

    public record RejectInput(String reason) {}

    // ── shared pieces ────────────────────────────────────────────────────────────

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AddressView(String line1, String line2, String city, String region, String postalCode, String country) {}

    public record PersonRef(UUID memberId, String name) {}

    public record TotalsView(BigDecimal subtotal, BigDecimal shipping, BigDecimal vatRate, BigDecimal vat, BigDecimal total) {}

    public record ContentView(String sku, String name, int quantity) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OrderLineView(
            String key,
            String kind,
            UUID itemId,
            String sku,
            String name,
            String image,
            String brand,
            String category,
            String grade,
            int unitsPerItem,
            int quantity,
            BigDecimal listUnitPrice,
            BigDecimal unitPrice,
            BigDecimal lineTotal,
            List<ContentView> contents,
            String allocationId,
            String quoteId) {
        public OrderLineView(String key, String kind, UUID itemId, String sku, String name, String image, String brand,
                             String category, String grade, int unitsPerItem, int quantity, BigDecimal listUnitPrice,
                             BigDecimal unitPrice, BigDecimal lineTotal, List<ContentView> contents) {
            this(key, kind, itemId, sku, name, image, brand, category, grade, unitsPerItem, quantity, listUnitPrice, unitPrice,
                    lineTotal, contents, null, null);
        }
    }

    public record DeliveryOptionView(String id, BigDecimal fee, int minDays, int maxDays) {}

    // ── quote ────────────────────────────────────────────────────────────────────

    public record CreditView(BigDecimal limit, BigDecimal used, BigDecimal available) {}

    public record QuoteView(
            List<OrderLineView> lines,
            TotalsView totals,
            String currency,
            boolean needsApproval,
            BigDecimal approvalLimit,
            List<DeliveryOptionView> deliveryOptions,
            Map<String, Boolean> paymentMethods,
            CreditView credit,
            List<Map<String, Object>> problems) {}

    // ── order ────────────────────────────────────────────────────────────────────

    public record StatusEventView(String status, Instant at) {}

    public record CustomerView(String companyName, String contactName, String email, String phone, String taxId) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CardView(String brand, String last4) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PaymentView(String mode, String reference, CardView card) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ShipToView(UUID warehouseId, String name, String code, String contactName, String contactPhone,
                             String receivingHours) {}

    public record ShipmentItemView(String key, int quantity) {}

    public record ShipmentEventView(String status, Instant at, String location) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DestinationView(UUID warehouseId, String name, String city, String country) {}

    public record ProofOfDeliveryView(String reference, String receivedBy, Instant at) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ShipmentView(
            UUID id,
            String carrier,
            String trackingNumber,
            List<ShipmentItemView> items,
            List<ShipmentEventView> events,
            String mode,
            String origin,
            DestinationView destination,
            Instant eta,
            BigDecimal weightKg,
            List<Object> parcels,
            int parcelCount,
            ProofOfDeliveryView proofOfDelivery) {}

    public record OrderApprovalView(String requestId, PersonRef requestedBy, Instant requestedAt, PersonRef approvedBy,
                                    Instant approvedAt, BigDecimal limit) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OrderView(
            String id,
            UUID uuid,
            Instant createdAt,
            String status,
            List<StatusEventView> statusHistory,
            PersonRef placedBy,
            CustomerView customer,
            AddressView billingAddress,
            AddressView shippingAddress,
            String deliveryOption,
            String purchaseOrder,
            String notes,
            List<OrderLineView> lines,
            TotalsView totals,
            String currency,
            String paymentMethod,
            PaymentView payment,
            String invoiceId,
            List<ShipmentView> shipments,
            Instant deliveredAt,
            String incoterm,
            ShipToView shipTo,
            String requestedDeliveryDate,
            boolean allowPartialShipments,
            OrderApprovalView approval,
            BigDecimal amountPaid,
            BigDecimal balanceDue,
            Instant cancelledAt,
            String cancelReason,
            String quoteId,
            Instant autoCancelAt) {}

    public record CompanyRef(UUID id, String name, String countryCode) {}

    public record ErpView(boolean enabled, String salesOrder, Instant syncedAt, String error) {}

    /** The admin's order: the distributor's view (flattened into it) plus company, stock push and ERPNext state. */
    public record AdminOrderView(
            @JsonUnwrapped OrderView order,
            CompanyRef company,
            Instant stockPushedAt,
            String stockPushError,
            ErpView erp) {}

    // ── admin actions ───────────────────────────────────────────────────────────

    public record ShipInput(String carrier, String trackingNumber, Integer parcels, BigDecimal weightKg, Instant eta,
                            String mode) {}

    public record DeliverInput(String receivedBy, String reference) {}

    // ── approvals ────────────────────────────────────────────────────────────────

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OrderDraftView(
            List<OrderLineView> lines,
            TotalsView totals,
            String deliveryOption,
            String purchaseOrder,
            String notes,
            String incoterm,
            ShipToView shipTo,
            String requestedDeliveryDate,
            boolean allowPartialShipments,
            String paymentMethod,
            CustomerView customer,
            AddressView billingAddress,
            AddressView shippingAddress) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ApprovalView(
            String id,
            UUID uuid,
            Instant createdAt,
            String status,
            PersonRef requestedBy,
            BigDecimal approvalLimit,
            OrderDraftView order,
            Instant decidedAt,
            PersonRef decidedBy,
            String rejectionReason,
            String orderId,
            CompanyRef company) {}

    public record ApprovalDecisionView(ApprovalView request, OrderView order) {}
}
