package com.buyology.ecommerce.distributor.store;

import com.buyology.ecommerce.common.response.PageResponse;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.service.CompanyContextResolver;
import com.buyology.ecommerce.distributor.company.service.CompanyContextResolver.CompanyContext;
import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.OrderItem;
import com.buyology.ecommerce.order.domain.enums.DeliveryMethod;
import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import com.buyology.ecommerce.order.exception.OrderNotFoundException;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.order.service.OrderService;
import com.buyology.ecommerce.product.domain.ProductMedia;
import com.buyology.ecommerce.product.repository.ProductMediaRepository;
import com.buyology.ecommerce.product.repository.ProductTranslationRepository;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * "Store orders": the retail orders placed on the regional storefront that the distributor's region store
 * fulfils, and moving them through packing and delivery with a carrier and tracking number. Only what
 * fulfilment needs of the customer is shown (name, phone, delivery address, the items); refunds and
 * cancellations stay with Dithari staff. Status changes go through OrderService, so the storefront's own
 * transition rules, emails and push notifications apply unchanged.
 */
@Service
public class DistributorStoreOrderService {

    /** What a distributor may move an order to. */
    static final Set<OrderStatus> FULFILMENT = EnumSet.of(OrderStatus.PACKAGING, OrderStatus.READY_FOR_PICKUP,
            OrderStatus.IN_COURIER, OrderStatus.IN_TRANSIT, OrderStatus.DELIVERED);

    /** "open": still to fulfil (a cash order may still be pending payment). */
    static final Set<OrderStatus> OPEN = EnumSet.of(OrderStatus.PENDING_PAYMENT, OrderStatus.PAID, OrderStatus.PACKAGING,
            OrderStatus.READY_FOR_PICKUP, OrderStatus.IN_COURIER, OrderStatus.IN_TRANSIT);

    static final Set<OrderStatus> DONE = EnumSet.of(OrderStatus.DELIVERED, OrderStatus.CANCELLED, OrderStatus.FAILED);

    public record StatusInput(String status, String carrier, String trackingNumber, String note) {}

    public record Customer(String name, String phone) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Address(String line1, String line2, String city, String region, String postalCode, String country) {}

    public record Pickup(String storeName, String storeAddress) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Item(UUID productId, String sku, String variantSku, String name, String image, int quantity,
                       BigDecimal unitPrice, BigDecimal lineTotal) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record StatusEvent(String status, Instant at, String note) {}

    public record StoreOrder(UUID id, String number, Instant createdAt, String status, String paymentMethod, boolean paid,
                             BigDecimal amountToCollect, String deliveryMethod, Customer customer, Address deliveryAddress,
                             Pickup pickup, List<Item> items, int otherSellerItems, BigDecimal total, String currency,
                             String carrier, String trackingNumber, List<StatusEvent> statusHistory,
                             List<String> allowedNext, boolean fulfilledByYou, Instant deliveredAt, Instant cancelledAt) {}

    private final CompanyContextResolver contexts;
    private final DistributorRetailOrderRepository retailOrders;
    private final OrderRepository orders;
    private final OrderService orderService;
    private final ProductTranslationRepository translations;
    private final ProductMediaRepository media;
    private final DistributorAudit audit;

    public DistributorStoreOrderService(CompanyContextResolver contexts, DistributorRetailOrderRepository retailOrders,
                                        OrderRepository orders, OrderService orderService,
                                        ProductTranslationRepository translations, ProductMediaRepository media,
                                        DistributorAudit audit) {
        this.contexts = contexts;
        this.retailOrders = retailOrders;
        this.orders = orders;
        this.orderService = orderService;
        this.translations = translations;
        this.media = media;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public PageResponse<StoreOrder> list(DistributorPrincipal principal, String status, String q, int page, int size) {
        UUID storeId = storeId(principal.companyId());
        Set<OrderStatus> statuses = statuses(status);
        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        if (needle.startsWith("#")) needle = needle.substring(1);
        if (needle.length() > 80) throw DistributorException.invalid("q", "The search is too long");
        String escaped = needle.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        Page<Order> result = retailOrders.findForStore(storeId, statuses.stream().map(Enum::name).toList(), needle,
                escaped + "%", "%" + escaped + "%",
                PageRequest.of(Math.max(0, page), Math.max(1, Math.min(size <= 0 ? 50 : size, 100))));
        return PageResponse.of(result, views(principal, storeId, result.getContent()));
    }

    @Transactional(readOnly = true)
    public StoreOrder get(DistributorPrincipal principal, UUID orderId) {
        UUID storeId = storeId(principal.companyId());
        return views(principal, storeId, List.of(load(orderId, storeId))).get(0);
    }

    @Transactional
    public StoreOrder move(DistributorPrincipal principal, UUID orderId, StatusInput input) {
        UUID storeId = storeId(principal.companyId());
        Order order = load(orderId, storeId);
        if (input == null || input.status() == null || input.status().isBlank()) {
            throw DistributorException.invalid("status", "Choose the status to move the order to");
        }
        OrderStatus next = parse(input.status());
        if (next == null || !FULFILMENT.contains(next)) {
            throw DistributorException.badRequest("status_not_allowed",
                    "A store moves an order through packing and delivery only; refunds and cancellations are Dithari's");
        }
        if (!order.getItems().stream().allMatch(i -> storeId.equals(i.getStoreId()))) {
            throw DistributorException.conflict("mixed_order",
                    "This order also has items from other stores, so Dithari moves it");
        }
        String carrier = optional(input.carrier(), 80, "carrier");
        String tracking = optional(input.trackingNumber(), 80, "trackingNumber");
        String note = optional(input.note(), 500, "note");
        if (next == OrderStatus.IN_COURIER && order.getDeliveryMethod() != DeliveryMethod.PICKUP
                && ((carrier == null && isBlank(order.getCarrierName())) || (tracking == null && isBlank(order.getTrackingCode())))) {
            throw DistributorException.badRequest("carrier_required", "Name the carrier and the tracking number");
        }
        OrderStatus from = order.getStatus();
        if (!orderService.allowsTransition(order, next)) {
            throw DistributorException.conflict("invalid_transition", "The order cannot move to " + api(next) + " now")
                    .with("from", api(from)).with("to", api(next));
        }
        try {
            orderService.storeFulfilmentUpdate(order.getId(), storeId, principal.userId(), next, carrier, tracking, note);
        } catch (OrderNotFoundException e) {
            throw DistributorException.notFound();
        } catch (IllegalStateException e) {
            throw DistributorException.conflict("invalid_transition", "The order cannot move to " + api(next) + " now")
                    .with("from", api(from)).with("to", api(next));
        }
        audit.success("DISTRIBUTOR_STORE_ORDER_STATUS", "Order", order.getId(), "from", api(from), "to", api(next));
        return views(principal, storeId, List.of(orders.findById(order.getId()).orElseThrow(DistributorException::notFound))).get(0);
    }

    // ── helpers ──────────────────────────────────────────────────────────────────

    private UUID storeId(UUID companyId) {
        CompanyContext context = contexts.of(companyId);
        if (context.store() == null) {
            throw DistributorException.conflict("store_not_configured", "Your company is not linked to a regional store yet");
        }
        return context.store().getId();
    }

    /** The order, when it has a line of this store and is one the store sees (not an unpaid online order). */
    private Order load(UUID orderId, UUID storeId) {
        Order order = orders.findById(orderId).orElseThrow(DistributorException::notFound);
        boolean ours = order.getItems().stream().anyMatch(i -> storeId.equals(i.getStoreId()));
        boolean visible = order.getStatus() != OrderStatus.PENDING_PAYMENT || order.isCashOnDelivery();
        if (!ours || !visible || order.getDeletedAt() != null) throw DistributorException.notFound();
        return order;
    }

    static Set<OrderStatus> statuses(String status) {
        if (status == null || status.isBlank()) {
            Set<OrderStatus> all = EnumSet.copyOf(OPEN);
            all.addAll(DONE);
            return all;
        }
        String value = status.trim().toLowerCase(Locale.ROOT);
        if ("open".equals(value)) return OPEN;
        if ("done".equals(value)) return DONE;
        OrderStatus one = parse(value);
        if (one == null || (!OPEN.contains(one) && !DONE.contains(one))) {
            throw DistributorException.invalid("status", "Unknown status");
        }
        return EnumSet.of(one);
    }

    static OrderStatus parse(String value) {
        try {
            return OrderStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static String api(OrderStatus status) {
        return status == null ? null : status.name().toLowerCase(Locale.ROOT);
    }

    /** The number the customer's emails show: "#" and the first 8 characters of the id. */
    static String number(UUID id) {
        return "#" + id.toString().substring(0, 8).toUpperCase(Locale.ROOT);
    }

    private List<StoreOrder> views(DistributorPrincipal principal, UUID storeId, List<Order> list) {
        if (list.isEmpty()) return List.of();
        List<UUID> productIds = list.stream().flatMap(o -> o.getItems().stream())
                .filter(i -> storeId.equals(i.getStoreId())).map(OrderItem::getProductId).distinct().toList();
        Map<UUID, String> titles = new HashMap<>();
        Map<UUID, String> images = new HashMap<>();
        if (!productIds.isEmpty()) {
            for (Object[] row : translations.findTitleRowsByProductIds(productIds)) {
                UUID id = (UUID) row[0];
                if ("EN".equalsIgnoreCase(String.valueOf(row[1])) || !titles.containsKey(id)) titles.put(id, (String) row[2]);
            }
            media.findByProductIdIn(productIds).stream()
                    .filter(m -> m.getUrl() != null && m.getUrl().startsWith("https://"))
                    .filter(m -> m.getMediaType() == null || m.getMediaType() == ProductMedia.MediaType.IMAGE)
                    .sorted(Comparator.comparing((ProductMedia m) -> !Boolean.TRUE.equals(m.getIsPrimary()))
                            .thenComparing(m -> m.getOrderIndex() == null ? Integer.MAX_VALUE : m.getOrderIndex()))
                    .forEach(m -> images.putIfAbsent(m.getProduct().getId(), m.getUrl()));
        }
        boolean canFulfil = principal.can(DistributorAction.STORE_ORDERS_FULFIL);
        List<StoreOrder> out = new ArrayList<>();
        for (Order order : list) out.add(view(order, storeId, titles, images, canFulfil));
        return out;
    }

    private StoreOrder view(Order o, UUID storeId, Map<UUID, String> titles, Map<UUID, String> images, boolean canFulfil) {
        List<Item> items = o.getItems().stream().filter(i -> storeId.equals(i.getStoreId()))
                .map(i -> new Item(i.getProductId(), i.getProductSku(), i.getVariantSku(),
                        titles.getOrDefault(i.getProductId(), i.getProductSku()), images.get(i.getProductId()),
                        i.getQuantity() == null ? 0 : i.getQuantity(), Money.of(i.getUnitPrice()), Money.of(i.getTotalPrice())))
                .toList();
        int others = (int) o.getItems().stream().filter(i -> !storeId.equals(i.getStoreId())).count();
        boolean whole = others == 0;
        boolean pickup = o.getDeliveryMethod() == DeliveryMethod.PICKUP;
        String name = ((o.getRecipientFirstName() == null ? "" : o.getRecipientFirstName()) + " "
                + (o.getRecipientLastName() == null ? "" : o.getRecipientLastName())).trim();
        List<String> allowed = new ArrayList<>();
        if (whole && canFulfil) {
            for (OrderStatus next : FULFILMENT) {
                if (orderService.allowsTransition(o, next)) allowed.add(api(next));
            }
        }
        List<StatusEvent> history = o.getTrackingHistory() == null ? List.of() : o.getTrackingHistory().stream()
                .sorted(Comparator.comparing(e -> e.getCreatedAt() == null ? Instant.EPOCH : e.getCreatedAt()))
                .map(e -> new StatusEvent(api(e.getStatus()), e.getCreatedAt(),
                        // Only the store's own notes: staff and customer notes are not the distributor's to read.
                        "DISTRIBUTOR".equals(e.getActorRole()) ? e.getNotes() : null))
                .toList();
        boolean cash = o.isCashOnDelivery();
        return new StoreOrder(o.getId(), number(o.getId()), o.getCreatedAt(), api(o.getStatus()),
                cash ? "cash_on_delivery" : "online", o.isMoneyCollected(),
                cash && !o.isMoneyCollected() ? Money.of(o.getTotalAmount()) : null,
                o.getDeliveryMethod() == null ? null : o.getDeliveryMethod().name().toLowerCase(Locale.ROOT),
                new Customer(name.isEmpty() ? null : name, o.getRecipientPhone()),
                pickup ? null : new Address(o.getAddressLine1(), o.getAddressLine2(), o.getCity(), o.getState(),
                        o.getPostalCode(), o.getCountry()),
                pickup ? new Pickup(o.getPickupStoreName(), o.getPickupStoreAddress()) : null,
                items, others, Money.of(o.getTotalAmount()), o.getCurrency(), o.getCarrierName(), o.getTrackingCode(),
                history, allowed, whole, o.getDeliveredAt(), o.getCancelledAt());
    }

    private static String optional(String value, int max, String field) {
        if (value == null || value.isBlank()) return null;
        String trimmed = value.trim();
        if (trimmed.length() > max) throw DistributorException.invalid(field, field + " is too long");
        return trimmed;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
