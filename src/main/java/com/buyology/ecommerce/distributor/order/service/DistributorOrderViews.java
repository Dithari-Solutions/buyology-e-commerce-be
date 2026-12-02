package com.buyology.ecommerce.distributor.order.service;

import com.buyology.ecommerce.distributor.billing.DistributorInvoice;
import com.buyology.ecommerce.distributor.billing.DistributorInvoicePayment;
import com.buyology.ecommerce.distributor.billing.DistributorInvoicePaymentRepository;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.order.OrderDtos.AddressView;
import com.buyology.ecommerce.distributor.order.OrderDtos.CardView;
import com.buyology.ecommerce.distributor.order.OrderDtos.ContentView;
import com.buyology.ecommerce.distributor.order.OrderDtos.CustomerView;
import com.buyology.ecommerce.distributor.order.OrderDtos.DestinationView;
import com.buyology.ecommerce.distributor.order.OrderDtos.OrderApprovalView;
import com.buyology.ecommerce.distributor.order.OrderDtos.OrderLineView;
import com.buyology.ecommerce.distributor.order.OrderDtos.OrderView;
import com.buyology.ecommerce.distributor.order.OrderDtos.PaymentView;
import com.buyology.ecommerce.distributor.order.OrderDtos.PersonRef;
import com.buyology.ecommerce.distributor.order.OrderDtos.ProofOfDeliveryView;
import com.buyology.ecommerce.distributor.order.OrderDtos.ShipToView;
import com.buyology.ecommerce.distributor.order.OrderDtos.ShipmentEventView;
import com.buyology.ecommerce.distributor.order.OrderDtos.ShipmentItemView;
import com.buyology.ecommerce.distributor.order.OrderDtos.ShipmentView;
import com.buyology.ecommerce.distributor.order.OrderDtos.StatusEventView;
import com.buyology.ecommerce.distributor.order.OrderDtos.TotalsView;
import com.buyology.ecommerce.distributor.order.domain.DistributorApprovalRequest;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderEvent;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderLine;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import com.buyology.ecommerce.distributor.order.domain.DistributorPaymentMethod;
import com.buyology.ecommerce.distributor.order.domain.DistributorShipment;
import com.buyology.ecommerce.distributor.order.repository.DistributorApprovalRequestRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderEventRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderLineRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorShipmentRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Builds the dashboard's Order shape from the order tables, several orders at a time. */
@Component
public class DistributorOrderViews {

    private static final TypeReference<List<ContentView>> CONTENTS = new TypeReference<>() {};

    private final DistributorOrderLineRepository lines;
    private final DistributorOrderEventRepository events;
    private final DistributorShipmentRepository shipments;
    private final DistributorInvoiceRepository invoices;
    private final DistributorInvoicePaymentRepository payments;
    private final DistributorApprovalRequestRepository approvals;
    private final ObjectMapper objectMapper;
    private final com.buyology.ecommerce.distributor.allocation.DistributorAllocationRepository allocations;
    private final com.buyology.ecommerce.distributor.quote.DistributorQuoteRepository quotes;
    private final com.buyology.ecommerce.distributor.config.DistributorPolicyProperties policy;

    public DistributorOrderViews(DistributorOrderLineRepository lines, DistributorOrderEventRepository events,
                                 DistributorShipmentRepository shipments, DistributorInvoiceRepository invoices,
                                 DistributorInvoicePaymentRepository payments,
                                 DistributorApprovalRequestRepository approvals, ObjectMapper objectMapper,
                                 com.buyology.ecommerce.distributor.allocation.DistributorAllocationRepository allocations,
                                 com.buyology.ecommerce.distributor.quote.DistributorQuoteRepository quotes,
                                 com.buyology.ecommerce.distributor.config.DistributorPolicyProperties policy) {
        this.allocations = allocations;
        this.quotes = quotes;
        this.policy = policy;
        this.lines = lines;
        this.events = events;
        this.shipments = shipments;
        this.invoices = invoices;
        this.payments = payments;
        this.approvals = approvals;
        this.objectMapper = objectMapper;
    }

    public OrderView view(DistributorOrder order) {
        return views(List.of(order)).get(0);
    }

    public List<OrderView> views(List<DistributorOrder> orders) {
        if (orders.isEmpty()) return List.of();
        List<UUID> ids = orders.stream().map(DistributorOrder::getId).toList();
        Map<UUID, List<DistributorOrderLine>> linesByOrder = lines.findByOrderIdInOrderByPositionAsc(ids).stream()
                .collect(Collectors.groupingBy(DistributorOrderLine::getOrderId));
        Map<UUID, List<DistributorOrderEvent>> eventsByOrder = events.findByOrderIdInOrderByAtAsc(ids).stream()
                .collect(Collectors.groupingBy(DistributorOrderEvent::getOrderId));
        Map<UUID, List<DistributorShipment>> shipmentsByOrder = shipments.findByOrderIdInOrderByShippedAtAsc(ids).stream()
                .collect(Collectors.groupingBy(DistributorShipment::getOrderId));
        Map<UUID, DistributorInvoice> invoiceByOrder = invoices.findByOrderIdIn(ids).stream()
                .collect(Collectors.toMap(DistributorInvoice::getOrderId, Function.identity(), (a, b) -> a));
        Map<UUID, List<DistributorInvoicePayment>> paymentsByInvoice = invoiceByOrder.isEmpty() ? Map.of()
                : payments.findByInvoiceIdInOrderByPaidAtAsc(invoiceByOrder.values().stream().map(DistributorInvoice::getId).toList())
                .stream().collect(Collectors.groupingBy(DistributorInvoicePayment::getInvoiceId));
        List<UUID> approvalIds = orders.stream().map(DistributorOrder::getApprovalRequestId).filter(Objects::nonNull).toList();
        Map<UUID, DistributorApprovalRequest> approvalById = approvalIds.isEmpty() ? Map.of()
                : approvals.findAllById(approvalIds).stream().collect(Collectors.toMap(DistributorApprovalRequest::getId, Function.identity()));
        // Allocation and quote numbers, for the lines drawn from them and the order a quote became (checkpoint 2).
        List<UUID> allocationIds = linesByOrder.values().stream().flatMap(List::stream).map(DistributorOrderLine::getAllocationId)
                .filter(Objects::nonNull).distinct().toList();
        Map<UUID, String> allocationNumbers = allocationIds.isEmpty() ? Map.of() : allocations.findByIdIn(allocationIds).stream()
                .collect(Collectors.toMap(com.buyology.ecommerce.distributor.allocation.DistributorAllocation::getId,
                        com.buyology.ecommerce.distributor.allocation.DistributorAllocation::getNumber));
        java.util.Set<UUID> quoteIds = new java.util.HashSet<>();
        orders.stream().map(DistributorOrder::getQuoteId).filter(Objects::nonNull).forEach(quoteIds::add);
        linesByOrder.values().stream().flatMap(List::stream).map(DistributorOrderLine::getQuoteId).filter(Objects::nonNull)
                .forEach(quoteIds::add);
        Map<UUID, String> quoteNumbers = quoteIds.isEmpty() ? Map.of() : quotes.findByIdIn(quoteIds).stream()
                .collect(Collectors.toMap(com.buyology.ecommerce.distributor.quote.DistributorQuote::getId,
                        com.buyology.ecommerce.distributor.quote.DistributorQuote::getNumber));
        Refs refs = new Refs(allocationNumbers, quoteNumbers);

        List<OrderView> out = new ArrayList<>();
        for (DistributorOrder order : orders) {
            DistributorInvoice invoice = invoiceByOrder.get(order.getId());
            out.add(build(order, linesByOrder.getOrDefault(order.getId(), List.of()),
                    eventsByOrder.getOrDefault(order.getId(), List.of()),
                    shipmentsByOrder.getOrDefault(order.getId(), List.of()), invoice,
                    invoice == null ? List.of() : paymentsByInvoice.getOrDefault(invoice.getId(), List.of()),
                    order.getApprovalRequestId() == null ? null : approvalById.get(order.getApprovalRequestId()), refs));
        }
        return out;
    }

    /** The allocation and quote numbers of the orders being built, by id. */
    private record Refs(Map<UUID, String> allocations, Map<UUID, String> quotes) {
        static final Refs NONE = new Refs(Map.of(), Map.of());
    }

    /** A line's key: {@code allocation:AL-…} for a line drawn from an allocation, else {@code kind:itemId}. */
    private static String key(DistributorOrderLine line, Refs refs) {
        String allocation = line.getAllocationId() == null ? null : refs.allocations().get(line.getAllocationId());
        return allocation != null ? "allocation:" + allocation : line.key();
    }

    /** When an unpaid bank-transfer order is cancelled automatically (DISTRIBUTOR_UNPAID_CANCEL_DAYS), or null. */
    java.time.Instant autoCancelAt(DistributorOrder order) {
        if (policy == null || policy.getUnpaidCancelDays() <= 0 || order.getStatus() != DistributorOrderStatus.AWAITING_PAYMENT
                || order.getPaymentMethod() != DistributorPaymentMethod.BANK_TRANSFER || order.getCreatedAt() == null) {
            return null;
        }
        return order.getCreatedAt().plus(java.time.Duration.ofDays(policy.getUnpaidCancelDays()));
    }

    private OrderView build(DistributorOrder order, List<DistributorOrderLine> orderLines,
                            List<DistributorOrderEvent> history, List<DistributorShipment> orderShipments,
                            DistributorInvoice invoice, List<DistributorInvoicePayment> paid,
                            DistributorApprovalRequest approval, Refs refs) {
        List<OrderLineView> lineViews = orderLines.stream().map(l -> line(l, refs)).toList();
        DistributorInvoicePayment cardPayment = paid.stream()
                .filter(p -> p.getMethod() == DistributorInvoicePayment.Method.CARD).reduce((a, b) -> b).orElse(null);
        DistributorInvoicePayment lastPayment = paid.isEmpty() ? null : paid.get(paid.size() - 1);
        PaymentView payment = new PaymentView(order.getPaymentMethod() == DistributorPaymentMethod.CARD ? "stripe" : "manual",
                lastPayment == null ? null : lastPayment.getReference(),
                cardPayment == null || cardPayment.getCardLast4() == null ? null
                        : new CardView(cardPayment.getCardBrand(), cardPayment.getCardLast4()));
        ShipToView shipTo = order.getShipToWarehouseId() == null ? null : new ShipToView(order.getShipToWarehouseId(),
                order.getShipToName(), order.getShipToCode(), order.getShipToContactName(), order.getShipToContactPhone(),
                order.getShipToReceivingHours());
        AddressView shipping = order.getShipLine1() == null ? null : new AddressView(order.getShipLine1(), order.getShipLine2(),
                order.getShipCity(), order.getShipRegion(), order.getShipPostalCode(), order.getShipCountry());
        List<ShipmentView> shipmentViews = orderShipments.stream()
                .map(shipment -> shipment(shipment, order, orderLines, refs)).toList();
        OrderApprovalView approvalView = approval == null ? null : new OrderApprovalView(approval.getNumber(),
                new PersonRef(approval.getRequestedByMemberId(), approval.getRequestedByName()), approval.getCreatedAt(),
                new PersonRef(order.getApprovedByMemberId(), order.getApprovedByName()), order.getApprovedAt(),
                approval.getApprovalLimit());
        return new OrderView(order.getNumber(), order.getId(), order.getCreatedAt(), order.getStatus().api(),
                history.stream().map(e -> new StatusEventView(e.getStatus().api(), e.getAt())).toList(),
                new PersonRef(order.getPlacedByMemberId(), order.getPlacedByName()),
                new CustomerView(order.getCustomerCompanyName(), order.getCustomerContactName(), order.getCustomerEmail(),
                        order.getCustomerPhone(), order.getCustomerTaxId()),
                new AddressView(order.getBillLine1(), order.getBillLine2(), order.getBillCity(), order.getBillRegion(),
                        order.getBillPostalCode(), order.getBillCountry()),
                shipping, order.getDeliveryOption().api(), order.getPurchaseOrder(), order.getNotes(), lineViews,
                totals(order), order.getCurrency(), order.getPaymentMethod().api(), payment,
                invoice == null ? null : invoice.getNumber(), shipmentViews, order.getDeliveredAt(),
                order.getIncoterm().name(), shipTo,
                order.getRequestedDeliveryDate() == null ? null : order.getRequestedDeliveryDate().toString(),
                order.isAllowPartialShipments(), approvalView,
                invoice == null ? Money.ZERO : Money.of(invoice.getAmountPaid()),
                invoice == null ? Money.of(order.getTotal()) : invoice.balance(),
                order.getCancelledAt(), order.getCancelReason(),
                order.getQuoteId() == null ? null : refs.quotes().get(order.getQuoteId()), autoCancelAt(order));
    }

    public static TotalsView totals(DistributorOrder order) {
        return new TotalsView(order.getSubtotal(), order.getShipping(), Money.fraction(order.getVatRate()), order.getVat(),
                order.getTotal());
    }

    public OrderLineView line(DistributorOrderLine line) {
        return line(line, Refs.NONE);
    }

    private OrderLineView line(DistributorOrderLine line, Refs refs) {
        return new OrderLineView(key(line, refs), line.getKind().api(),
                line.getKind() == DistributorOrderLine.Kind.PRODUCT ? line.getCatalogItemId() : line.getPackageId(),
                line.getSku(), line.getName(), line.getImageUrl(), line.getBrand(), line.getCategory(), null,
                line.getUnitsPerItem(), line.getQuantity(), line.getListUnitPrice(), line.getUnitPrice(), line.getLineTotal(),
                contents(line.getContentsJson()),
                line.getAllocationId() == null ? null : refs.allocations().get(line.getAllocationId()),
                line.getQuoteId() == null ? null : refs.quotes().get(line.getQuoteId()));
    }

    private List<ContentView> contents(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return objectMapper.readValue(json, CONTENTS);
        } catch (Exception e) {
            return null;
        }
    }

    private static ShipmentView shipment(DistributorShipment shipment, DistributorOrder order,
                                         List<DistributorOrderLine> orderLines, Refs refs) {
        List<ShipmentEventView> shipmentEvents = new ArrayList<>();
        shipmentEvents.add(new ShipmentEventView("picked_up", shipment.getShippedAt(), "Dithari, Dubai"));
        if (shipment.getDeliveredAt() != null) {
            shipmentEvents.add(new ShipmentEventView("delivered", shipment.getDeliveredAt(),
                    order.getShipCity() == null ? "" : order.getShipCity()));
        }
        DestinationView destination = order.getShipToWarehouseId() == null ? null
                : new DestinationView(order.getShipToWarehouseId(), order.getShipToName(), order.getShipCity(),
                order.getShipCountry());
        ProofOfDeliveryView proof = shipment.getDeliveredAt() == null ? null
                : new ProofOfDeliveryView(shipment.getProofReference(), shipment.getReceivedBy(), shipment.getDeliveredAt());
        return new ShipmentView(shipment.getId(), shipment.getCarrier(), shipment.getTrackingNumber(),
                orderLines.stream().map(l -> new ShipmentItemView(key(l, refs), l.getQuantity())).toList(), shipmentEvents,
                shipment.getMode().api(), "Dithari, Dubai", destination, shipment.getEta(), shipment.getWeightKg(),
                List.of(), shipment.getParcelCount(), proof);
    }
}
