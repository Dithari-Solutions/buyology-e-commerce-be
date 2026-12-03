package com.buyology.ecommerce.order.repository;

import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.OrderItem;
import com.buyology.ecommerce.order.domain.enums.DeliveryMethod;
import com.buyology.ecommerce.order.domain.enums.OrderPaymentMethod;
import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The sales-per-product queries and the admin order list's date window, against a real Postgres.
 *
 * <p>The sales rows must count exactly the orders the revenue report counts: not PENDING_PAYMENT,
 * CANCELLED or FAILED, not trashed, created inside [from, to).
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Testcontainers
class ProductSalesQueryIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    private static final Instant NOV_1 = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant DEC_1 = Instant.parse("2026-12-01T00:00:00Z");

    @Autowired OrderItemRepository items;
    @Autowired OrderRepository orders;
    @Autowired EntityManager em;

    private final UUID productA = UUID.randomUUID();
    private final UUID productB = UUID.randomUUID();
    private final UUID productC = UUID.randomUUID();
    private final UUID store1 = UUID.randomUUID();
    private final UUID store2 = UUID.randomUUID();

    private Order o1;
    private Order o2;
    private Order o3;
    private Order o4;
    private Order failed;
    private Order o7;

    @BeforeEach
    void seed() {
        o1 = order(OrderStatus.PAID, "AED", "2026-11-10T09:00:00Z",
                item(productA, "SKU-A", store1, 2, "200.00"), item(productB, "SKU-B", store1, 1, "50.00"));
        o2 = order(OrderStatus.DELIVERED, "USD", "2026-11-15T09:00:00Z", item(productA, "SKU-A", store2, 1, "30.00"));
        o3 = order(OrderStatus.CANCELLED, "AED", "2026-11-20T09:00:00Z", item(productA, "SKU-A", store1, 5, "500.00"));
        o4 = order(OrderStatus.PENDING_PAYMENT, "AED", "2026-11-21T09:00:00Z", item(productA, "SKU-A", store1, 5, "500.00"));
        failed = order(OrderStatus.FAILED, "AED", "2026-11-21T10:00:00Z", item(productA, "SKU-A", store1, 5, "500.00"));
        Order trashed = order(OrderStatus.PAID, "AED", "2026-11-22T09:00:00Z", item(productA, "SKU-A", store1, 5, "500.00"));
        order(OrderStatus.PAID, "AED", "2026-12-01T00:00:00Z", item(productA, "SKU-A", store1, 7, "700.00"));
        o7 = order(OrderStatus.PAID, "AED", "2026-11-30T23:59:59Z", item(productC, "SKU-C", store2, 1, "10.00"));
        order(OrderStatus.PAID, "AED", "2026-10-31T23:59:59Z", item(productC, "SKU-C", store2, 9, "90.00"));

        em.createNativeQuery("UPDATE orders SET deleted_at = :t WHERE id = :id")
                .setParameter("t", Instant.now())
                .setParameter("id", trashed.getId())
                .executeUpdate();
        em.clear();
    }

    private OrderItem item(UUID productId, String sku, UUID storeId, int qty, String total) {
        OrderItem i = new OrderItem();
        i.setProductId(productId);
        i.setProductSku(sku);
        i.setStoreId(storeId);
        i.setQuantity(qty);
        i.setUnitPrice(new BigDecimal(total).divide(BigDecimal.valueOf(qty), 2, java.math.RoundingMode.HALF_UP));
        i.setTotalPrice(new BigDecimal(total));
        return i;
    }

    private Order order(OrderStatus status, String currency, String createdAt, OrderItem... lines) {
        Order order = new Order();
        order.setUserId(UUID.randomUUID());
        order.setAuthCredentialId(UUID.randomUUID());
        order.setCartId(UUID.randomUUID());
        order.setDeliveryMethod(DeliveryMethod.REGULAR);
        order.setStatus(status);
        order.setPaymentMethod(OrderPaymentMethod.ONLINE);
        order.setCurrency(currency);
        BigDecimal total = BigDecimal.ZERO;
        for (OrderItem line : lines) {
            line.setOrder(order);
            order.getItems().add(line);
            total = total.add(line.getTotalPrice());
        }
        order.setSubtotal(total);
        order.setShippingFee(BigDecimal.ZERO);
        order.setDiscount(BigDecimal.ZERO);
        order.setTotalAmount(total);
        Order saved = orders.saveAndFlush(order);

        // prePersist stamps "now" on both; the window tests need chosen times.
        Instant at = Instant.parse(createdAt);
        em.createNativeQuery("UPDATE orders SET created_at = :t WHERE id = :id")
                .setParameter("t", at).setParameter("id", saved.getId()).executeUpdate();
        em.createNativeQuery("UPDATE order_items SET created_at = :t WHERE order_id = :id")
                .setParameter("t", at).setParameter("id", saved.getId()).executeUpdate();
        return saved;
    }

    /** "productId|currency" -> [units, orders, revenue], with the recorded SKU checked on the way. */
    private Map<String, Object[]> totals(String storeId) {
        Map<String, Object[]> byKey = new HashMap<>();
        for (Object[] row : items.productSalesTotals(NOV_1, DEC_1, storeId)) {
            byKey.put(row[0].toString() + "|" + row[1], new Object[]{
                    ((Number) row[3]).longValue(), ((Number) row[4]).longValue(), (BigDecimal) row[5], row[2]});
        }
        return byKey;
    }

    private static void assertRow(Map<String, Object[]> totals, UUID product, String currency,
                                  long units, long orderCount, String revenue, String sku) {
        Object[] row = totals.get(product + "|" + currency);
        assertNotNull(row, "no row for " + product + " in " + currency);
        assertEquals(units, row[0], "units");
        assertEquals(orderCount, row[1], "orders");
        assertEquals(0, new BigDecimal(revenue).compareTo((BigDecimal) row[2]), "revenue");
        assertEquals(sku, row[3]);
    }

    // ── Sales per product ────────────────────────────────────────────────────

    @Test
    void onlyCountedOrdersInsideTheWindowAreSummedPerProductAndCurrency() {
        Map<String, Object[]> totals = totals(null);

        assertEquals(4, totals.size(), "A in AED and USD, B, C — nothing cancelled, pending, failed, "
                + "trashed or outside the window");
        assertRow(totals, productA, "AED", 2, 1, "200.00", "SKU-A");
        assertRow(totals, productA, "USD", 1, 1, "30.00", "SKU-A");
        assertRow(totals, productB, "AED", 1, 1, "50.00", "SKU-B");
        assertRow(totals, productC, "AED", 1, 1, "10.00", "SKU-C");
        assertEquals(3, items.countSalesOrders(NOV_1, DEC_1, null), "o1, o2 and the last-second o7");
    }

    @Test
    void theStoreFilterKeepsOnlyThatStoresLines() {
        Map<String, Object[]> totals = totals(store1.toString());

        assertEquals(2, totals.size());
        assertRow(totals, productA, "AED", 2, 1, "200.00", "SKU-A");
        assertRow(totals, productB, "AED", 1, 1, "50.00", "SKU-B");
        assertEquals(1, items.countSalesOrders(NOV_1, DEC_1, store1.toString()));
    }

    // ── The admin order list's date window ───────────────────────────────────

    private List<UUID> listed(Instant from, Instant before) {
        Page<Order> page = orders.findAllWithFilters(null, null, null, null, from, before, "",
                PageRequest.of(0, 50, Sort.by(Sort.Direction.DESC, "createdAt")));
        return page.getContent().stream().map(Order::getId).toList();
    }

    /** The order list with a search term already normalised as OrderService passes it (lower case). */
    private List<UUID> searched(String q) {
        Page<Order> page = orders.findAllWithFilters(null, null, null, null,
                Instant.parse("1970-01-01T00:00:00Z"), Instant.parse("9999-01-01T00:00:00Z"), q,
                PageRequest.of(0, 50, Sort.by(Sort.Direction.DESC, "createdAt")));
        return page.getContent().stream().map(Order::getId).toList();
    }

    @Test
    void theOrderListKeepsOrdersCreatedInsideTheWindowWhateverTheirStatus() {
        assertEquals(List.of(o7.getId(), failed.getId(), o4.getId(), o3.getId(), o2.getId(), o1.getId()),
                listed(NOV_1, DEC_1));
    }

    @Test
    void anOpenWindowListsEveryOrderButTheTrashedOne() {
        assertEquals(8, listed(Instant.parse("1970-01-01T00:00:00Z"), Instant.parse("9999-01-01T00:00:00Z")).size());
    }

    @Test
    void theSearchFindsAnOrderByItsNumberOrItsRecipient() {
        em.createNativeQuery("UPDATE orders SET recipient_first_name = 'Omar', recipient_last_name = 'Haddad', "
                        + "recipient_phone = '+971501234567' WHERE id = :id")
                .setParameter("id", o2.getId())
                .executeUpdate();
        em.clear();

        assertEquals(List.of(o2.getId()), searched("omar haddad"), "full name, any case");
        assertEquals(List.of(o2.getId()), searched("hadd"), "part of a name");
        assertEquals(List.of(o2.getId()), searched("0123456"), "part of the phone");
        assertEquals(List.of(o2.getId()), searched(o2.getId().toString().substring(0, 8)), "the order number");
        assertEquals(List.of(), searched("nobody"));
    }
}
