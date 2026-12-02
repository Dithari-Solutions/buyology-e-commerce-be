package com.buyology.ecommerce.distributor.order.service;

import com.buyology.ecommerce.common.response.PageResponse;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.billing.DistributorInvoice;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceService;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DistributorMailer;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.order.OrderDtos.AdminOrderView;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.order.OrderDtos.DeliverInput;
import com.buyology.ecommerce.distributor.order.OrderDtos.ErpView;
import com.buyology.ecommerce.distributor.order.OrderDtos.OrderView;
import com.buyology.ecommerce.distributor.order.OrderDtos.ShipInput;
import com.buyology.ecommerce.distributor.order.domain.DeliveryOption;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderEvent;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import com.buyology.ecommerce.distributor.order.domain.DistributorPaymentMethod;
import com.buyology.ecommerce.distributor.order.domain.DistributorShipment;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderEventRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorShipmentRepository;
import com.buyology.ecommerce.distributor.store.DistributorStockPushService;
import com.buyology.ecommerce.store.repository.CountryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Distributor orders after checkout: reading them, Dithari moving them through the lifecycle, payments
 * releasing them, and cancellation. Delivery pushes the units into the region store in the same
 * transaction, so an order is never "delivered" without its stock having arrived.
 */
@Service
public class DistributorOrderService {

    private static final Logger log = LoggerFactory.getLogger(DistributorOrderService.class);
    private static final int MAX_LIST = 500;

    private final DistributorOrderRepository orders;
    private final DistributorOrderEventRepository events;
    private final DistributorShipmentRepository shipments;
    private final DistributorInvoiceRepository invoices;
    private final DistributorInvoiceService invoiceService;
    private final DistributorCompanyRepository companies;
    private final CountryRepository countries;
    private final DistributorOrderViews views;
    private final DistributorStockPushService stockPush;
    private final DistributorErpSyncService erpSync;
    private final DistributorMailer mailer;
    private final DistributorAudit audit;
    private final DistributorProperties props;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate tx;
    private final com.buyology.ecommerce.distributor.notification.DistributorNotifier notifier;

    public DistributorOrderService(DistributorOrderRepository orders, DistributorOrderEventRepository events,
                                   DistributorShipmentRepository shipments, DistributorInvoiceRepository invoices,
                                   DistributorInvoiceService invoiceService, DistributorCompanyRepository companies,
                                   CountryRepository countries, DistributorOrderViews views,
                                   DistributorStockPushService stockPush, DistributorErpSyncService erpSync,
                                   DistributorMailer mailer, DistributorAudit audit, DistributorProperties props,
                                   ApplicationEventPublisher eventPublisher, PlatformTransactionManager transactionManager,
                                   com.buyology.ecommerce.distributor.notification.DistributorNotifier notifier) {
        this.orders = orders;
        this.events = events;
        this.shipments = shipments;
        this.invoices = invoices;
        this.invoiceService = invoiceService;
        this.companies = companies;
        this.countries = countries;
        this.views = views;
        this.stockPush = stockPush;
        this.erpSync = erpSync;
        this.mailer = mailer;
        this.audit = audit;
        this.props = props;
        this.eventPublisher = eventPublisher;
        this.tx = new TransactionTemplate(transactionManager);
        this.notifier = notifier;
    }

    // ── distributor reads ───────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<OrderView> list(UUID companyId, String status) {
        PageRequest page = PageRequest.of(0, MAX_LIST);
        if (status == null || status.isBlank()) {
            return views.views(orders.findByCompanyIdOrderByCreatedAtDesc(companyId, page));
        }
        DistributorOrderStatus filter = DistributorOrderStatus.fromApi(status);
        if (filter == null) throw DistributorException.invalid("status", "Unknown order status");
        return views.views(orders.findByCompanyIdAndStatusOrderByCreatedAtDesc(companyId, filter, page));
    }

    @Transactional(readOnly = true)
    public OrderView get(UUID companyId, String idOrNumber) {
        return views.view(find(companyId, idOrNumber));
    }

    public DistributorOrder find(UUID companyId, String idOrNumber) {
        UUID uuid = parseUuid(idOrNumber);
        return (uuid != null ? orders.findByIdAndCompanyId(uuid, companyId)
                : orders.findByNumberAndCompanyId(idOrNumber, companyId))
                .orElseThrow(DistributorException::notFound);
    }

    // ── distributor cancel ──────────────────────────────────────────────────────

    /**
     * A distributor may cancel its own order while nothing has been paid and Dithari has not started on it
     * (awaiting_payment, or placed on account). A buyer only their own orders; the owner any.
     */
    @Transactional
    public OrderView cancelByDistributor(DistributorPrincipal principal, String idOrNumber) {
        DistributorOrder order = find(principal.companyId(), idOrNumber);
        if (principal.role() != DistributorMember.Role.OWNER && !order.getPlacedByMemberId().equals(principal.memberId())) {
            throw DistributorException.forbidden();
        }
        DistributorInvoice invoice = invoices.findByOrderId(order.getId()).orElse(null);
        boolean paidSomething = invoice != null && Money.positive(invoice.getAmountPaid());
        boolean cancellable = order.getStatus() == DistributorOrderStatus.AWAITING_PAYMENT
                || order.getStatus() == DistributorOrderStatus.PLACED;
        if (!cancellable || paidSomething) {
            throw DistributorException.conflict("cannot_cancel",
                    "This order can no longer be cancelled from the dashboard; contact Dithari");
        }
        cancel(order, principal.userId(), "Cancelled by " + principal.name());
        return views.view(order);
    }

    // ── admin ────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public PageResponse<AdminOrderView> adminList(String status, UUID companyId, String q, int page, int size) {
        DistributorOrderStatus filter = DistributorOrderStatus.fromApi(status);
        if (status != null && !status.isBlank() && filter == null) {
            throw DistributorException.invalid("status", "Unknown order status");
        }
        PageRequest pageable = PageRequest.of(Math.max(0, page), Math.max(1, Math.min(size, 200)));
        Page<DistributorOrder> result = q == null || q.isBlank()
                ? orders.findForAdmin(filter, companyId, pageable)
                : orders.searchForAdmin(filter, companyId, "%" + q.trim().toLowerCase() + "%", pageable);
        return PageResponse.of(result, adminViews(result.getContent()));
    }

    @Transactional(readOnly = true)
    public AdminOrderView adminGet(String idOrNumber) {
        return adminViews(List.of(findAny(idOrNumber))).get(0);
    }

    @Transactional
    public AdminOrderView markProcessing(String idOrNumber, UUID adminId) {
        DistributorOrder order = findAny(idOrNumber);
        OrderTransitions.requireManual(order.getStatus(), DistributorOrderStatus.PROCESSING);
        Instant now = Instant.now();
        order.setStatus(DistributorOrderStatus.PROCESSING);
        order.setProcessingAt(now);
        orders.save(order);
        events.save(new DistributorOrderEvent(order.getId(), DistributorOrderStatus.PROCESSING, now, adminId, null));
        audit.success("DISTRIBUTOR_ORDER_STATUS", DistributorAudit.ORDER, order.getId(), "from", "placed", "to", "processing");
        return adminViews(List.of(order)).get(0);
    }

    @Transactional
    public AdminOrderView ship(String idOrNumber, ShipInput input, UUID adminId) {
        DistributorOrder order = findAny(idOrNumber);
        OrderTransitions.requireManual(order.getStatus(), DistributorOrderStatus.SHIPPED);
        if (input == null) throw DistributorException.invalid("body", "Carrier, tracking number and parcels are required");
        String carrier = required(input.carrier(), 80, "carrier");
        String tracking = required(input.trackingNumber(), 80, "trackingNumber");
        int parcels = input.parcels() == null ? 0 : input.parcels();
        if (parcels < 1 || parcels > 10_000) throw DistributorException.invalid("parcels", "At least one parcel");
        if (input.weightKg() != null && (input.weightKg().signum() < 0 || input.weightKg().compareTo(new BigDecimal("1000000")) > 0)) {
            throw DistributorException.invalid("weightKg", "The weight is not valid");
        }
        DistributorShipment.Mode mode = "freight".equalsIgnoreCase(input.mode())
                || (input.mode() == null && order.getDeliveryOption() == DeliveryOption.FREIGHT)
                ? DistributorShipment.Mode.FREIGHT : DistributorShipment.Mode.PARCEL;
        Instant now = Instant.now();
        DistributorShipment shipment = new DistributorShipment();
        shipment.setOrderId(order.getId());
        shipment.setCarrier(carrier);
        shipment.setTrackingNumber(tracking);
        shipment.setMode(mode);
        shipment.setParcelCount(parcels);
        shipment.setWeightKg(input.weightKg());
        shipment.setEta(input.eta());
        shipment.setShippedAt(now);
        shipments.save(shipment);

        order.setStatus(DistributorOrderStatus.SHIPPED);
        order.setShippedAt(now);
        orders.save(order);
        events.save(new DistributorOrderEvent(order.getId(), DistributorOrderStatus.SHIPPED, now, adminId, null));
        audit.success("DISTRIBUTOR_ORDER_STATUS", DistributorAudit.ORDER, order.getId(), "from", "processing", "to", "shipped",
                "count", parcels);
        mailer.orderShipped(recipients(order, DistributorNotifier.ORDER_SHIPPED, DistributorNotifier.params("orderId", order.getNumber(),
                "carrier", carrier, "trackingNumber", tracking), "/orders/" + order.getNumber(), DistributorMember.Role.LOGISTICS),
                order.getNumber(), carrier, tracking);
        return adminViews(List.of(order)).get(0);
    }

    @Transactional
    public AdminOrderView deliver(String idOrNumber, DeliverInput input, UUID adminId) {
        DistributorOrder order = findAny(idOrNumber);
        OrderTransitions.requireManual(order.getStatus(), DistributorOrderStatus.DELIVERED);
        Instant now = Instant.now();
        String receivedBy = input == null ? null : optional(input.receivedBy(), 120, "receivedBy");
        String reference = input == null ? null : optional(input.reference(), 120, "reference");
        List<DistributorShipment> orderShipments = shipments.findByOrderIdOrderByShippedAtAsc(order.getId());
        for (DistributorShipment shipment : orderShipments) {
            if (shipment.getDeliveredAt() == null) {
                shipment.setDeliveredAt(now);
                shipment.setReceivedBy(receivedBy);
                shipment.setProofReference(reference);
                shipments.save(shipment);
            }
        }
        order.setStatus(DistributorOrderStatus.DELIVERED);
        order.setDeliveredAt(now);
        // The units arrive in the region store with the delivery, or the delivery does not happen.
        stockPush.push(order);
        orders.save(order);
        events.save(new DistributorOrderEvent(order.getId(), DistributorOrderStatus.DELIVERED, now, adminId, null));
        audit.success("DISTRIBUTOR_ORDER_STATUS", DistributorAudit.ORDER, order.getId(), "from", "shipped", "to", "delivered");
        mailer.orderDelivered(recipients(order, DistributorNotifier.ORDER_DELIVERED, DistributorNotifier.params("orderId",
                order.getNumber()), "/my-store", DistributorMember.Role.LOGISTICS), order.getNumber());
        return adminViews(List.of(order)).get(0);
    }

    /** Retries the store push of a delivered order that has none recorded. A no-op otherwise. */
    @Transactional
    public AdminOrderView retryStockPush(String idOrNumber) {
        DistributorOrder order = findAny(idOrNumber);
        if (order.getStatus() != DistributorOrderStatus.DELIVERED) {
            throw DistributorException.conflict("invalid_transition", "Only a delivered order's stock can be pushed")
                    .with("from", order.getStatus().api());
        }
        if (order.getStockPushedAt() == null) {
            stockPush.push(order);
            orders.save(order);
        }
        return adminViews(List.of(order)).get(0);
    }

    @Transactional
    public AdminOrderView cancelByAdmin(String idOrNumber, String reason, UUID adminId) {
        DistributorOrder order = findAny(idOrNumber);
        if (reason == null || reason.isBlank()) throw DistributorException.badRequest("reason_required", "Give a reason");
        if (reason.length() > 500) throw DistributorException.badRequest("reason_too_long", "The reason is 500 characters at most");
        OrderTransitions.requireManual(order.getStatus(), DistributorOrderStatus.CANCELLED);
        cancel(order, adminId, reason.trim());
        return adminViews(List.of(order)).get(0);
    }

    public AdminOrderView erpResync(String idOrNumber) {
        DistributorOrder order = tx.execute(status -> findAny(idOrNumber));
        if (order.getStatus() == DistributorOrderStatus.AWAITING_PAYMENT || order.getStatus() == DistributorOrderStatus.CANCELLED) {
            throw DistributorException.conflict("invalid_transition", "Only placed orders go to ERPNext")
                    .with("from", order.getStatus().api());
        }
        if (!erpSync.enabled()) {
            throw DistributorException.conflict("erp_disabled", "ERPNext order sync is off (DISTRIBUTOR_ERP_SYNC_ORDERS)");
        }
        String outcome = erpSync.sync(order.getId());
        audit.success("DISTRIBUTOR_ORDER_ERP_RESYNC", DistributorAudit.ORDER, order.getId(), "to", outcome.startsWith("Failed") ? "failed" : "ok");
        return tx.execute(status -> adminViews(List.of(orders.findById(order.getId()).orElseThrow())).get(0));
    }

    // ── payment release ─────────────────────────────────────────────────────────

    /**
     * Moves orders whose invoice is now paid in full from awaiting_payment to placed. Called in the
     * payment's transaction (card webhook or transfer approval); orders in any other status are left alone,
     * so calling it twice is harmless.
     */
    public void releaseAfterPayment(Collection<DistributorInvoice> paidInvoices, String reference) {
        Instant now = Instant.now();
        for (DistributorInvoice invoice : paidInvoices) {
            DistributorOrder order = orders.findById(invoice.getOrderId()).orElse(null);
            if (order == null || order.getStatus() != DistributorOrderStatus.AWAITING_PAYMENT) continue;
            order.setStatus(DistributorOrderStatus.PLACED);
            order.setPlacedAt(now);
            orders.save(order);
            events.save(new DistributorOrderEvent(order.getId(), DistributorOrderStatus.PLACED, now, null,
                    reference == null ? null : "Paid: " + cut(reference, 480)));
            audit.success("DISTRIBUTOR_ORDER_STATUS", DistributorAudit.ORDER, order.getId(), "from", "awaiting_payment",
                    "to", "placed");
            mailer.orderPaid(recipients(order, DistributorNotifier.ORDER_PAID, DistributorNotifier.params("orderId",
                    order.getNumber()), "/orders/" + order.getNumber()), order.getNumber());
            erpSync.syncAfterCommit(order.getId());
        }
    }

    // ── unpaid card orders ───────────────────────────────────────────────────────

    /** Cancels card orders still unpaid after the expiry window, so their stock goes back on sale. */
    @Scheduled(fixedDelayString = "${distributor.card-order-sweep-interval-ms:900000}", initialDelay = 600_000)
    public void cancelExpiredCardOrders() {
        int hours = props.getCardOrderExpiryHours();
        if (hours <= 0) return;
        Instant cutoff = Instant.now().minus(Duration.ofHours(hours));
        List<UUID> expired = tx.execute(status -> orders.findByPaymentMethodAndStatusAndCreatedAtBefore(
                DistributorPaymentMethod.CARD, DistributorOrderStatus.AWAITING_PAYMENT, cutoff).stream()
                .map(DistributorOrder::getId).toList());
        if (expired == null) return;
        for (UUID orderId : expired) {
            try {
                tx.executeWithoutResult(status -> orders.findById(orderId).ifPresent(order -> {
                    DistributorInvoice invoice = invoices.findByOrderId(order.getId()).orElse(null);
                    if (order.getStatus() != DistributorOrderStatus.AWAITING_PAYMENT
                            || (invoice != null && Money.positive(invoice.getAmountPaid()))) return;
                    cancel(order, null, "Card payment not completed within " + hours + " hours");
                }));
            } catch (RuntimeException e) {
                log.warn("[DISTRIBUTOR] could not expire unpaid card order {}: {}", orderId, e.toString());
            }
        }
    }

    // ── shared ───────────────────────────────────────────────────────────────────

    /** Cancels: voids the invoice, returns the reserved stock (by status), tells Stripe and the team. */
    void cancel(DistributorOrder order, UUID actorId, String reason) {
        Instant now = Instant.now();
        String from = order.getStatus().api();
        order.setStatus(DistributorOrderStatus.CANCELLED);
        order.setCancelledAt(now);
        order.setCancelReason(cut(reason, 500));
        orders.save(order);
        events.save(new DistributorOrderEvent(order.getId(), DistributorOrderStatus.CANCELLED, now, actorId, cut(reason, 500)));
        invoiceService.voidFor(order, now);
        audit.success("DISTRIBUTOR_ORDER_STATUS", DistributorAudit.ORDER, order.getId(), "from", from, "to", "cancelled");
        eventPublisher.publishEvent(new DistributorOrderCancelledEvent(order.getId(), order.getCompanyId()));
        mailer.orderCancelled(recipients(order, DistributorNotifier.ORDER_CANCELLED, DistributorNotifier.params("orderId",
                order.getNumber(), "reason", reason), "/orders/" + order.getNumber()), order.getNumber(), reason);
    }

    /**
     * The owners, the given roles and whoever placed the order: each gets the event in their in-app feed, and
     * the returned addresses are those who keep its email on.
     */
    private Set<String> recipients(DistributorOrder order, String event, Map<String, Object> params, String href,
                                   DistributorMember.Role... extraRoles) {
        DistributorMember.Role[] roles = new DistributorMember.Role[extraRoles.length + 1];
        roles[0] = DistributorMember.Role.OWNER;
        System.arraycopy(extraRoles, 0, roles, 1, extraRoles.length);
        return notifier.fanOut(order.getCompanyId(), event, params, href,
                notifier.team(order.getCompanyId(), order.getPlacedByMemberId(), roles));
    }

    private DistributorOrder findAny(String idOrNumber) {
        UUID uuid = parseUuid(idOrNumber);
        return (uuid != null ? orders.findById(uuid) : orders.findByNumber(idOrNumber))
                .orElseThrow(DistributorException::notFound);
    }

    private List<AdminOrderView> adminViews(List<DistributorOrder> list) {
        if (list.isEmpty()) return List.of();
        List<OrderView> orderViews = views.views(list);
        Map<UUID, DistributorCompany> companyById = companies.findAllById(
                        list.stream().map(DistributorOrder::getCompanyId).distinct().toList()).stream()
                .collect(Collectors.toMap(DistributorCompany::getId, Function.identity()));
        Map<UUID, String> countryCodes = countries.findAllById(companyById.values().stream()
                        .map(DistributorCompany::getCountryId).distinct().toList()).stream()
                .collect(Collectors.toMap(c -> c.getId(), c -> c.getCode()));
        boolean erpEnabled = erpSync.enabled();
        return java.util.stream.IntStream.range(0, list.size()).mapToObj(i -> {
            DistributorOrder order = list.get(i);
            DistributorCompany company = companyById.get(order.getCompanyId());
            return new AdminOrderView(orderViews.get(i),
                    company == null ? null : new CompanyRef(company.getId(), company.getName(), countryCodes.get(company.getCountryId())),
                    order.getStockPushedAt(), order.getStockPushError(),
                    new ErpView(erpEnabled, order.getErpSalesOrder(), order.getErpSyncedAt(), order.getErpSyncError()));
        }).toList();
    }

    private static String required(String value, int max, String field) {
        String trimmed = value == null ? null : value.trim();
        if (trimmed == null || trimmed.isEmpty() || trimmed.length() > max) {
            throw DistributorException.invalid(field, field + " is required (up to " + max + " characters)");
        }
        return trimmed;
    }

    private static String optional(String value, int max, String field) {
        if (value == null || value.isBlank()) return null;
        String trimmed = value.trim();
        if (trimmed.length() > max) throw DistributorException.invalid(field, field + " is too long");
        return trimmed;
    }

    private static String cut(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }

    static UUID parseUuid(String value) {
        if (value == null || value.length() != 36) return null;
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
