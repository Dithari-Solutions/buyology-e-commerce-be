package com.buyology.ecommerce.order.repository;

import com.buyology.ecommerce.order.domain.OrderItem;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface OrderItemRepository extends JpaRepository<OrderItem, UUID> {

    List<OrderItem> findAllByOrderId(UUID orderId);

    @Query("SELECT COUNT(i) FROM OrderItem i WHERE i.supplierId = :supplierId")
    long countBySupplierId(@Param("supplierId") UUID supplierId);

    @Query("SELECT COALESCE(SUM(i.totalPrice), 0) FROM OrderItem i WHERE i.supplierId = :supplierId")
    BigDecimal sumRevenueBySupplierId(@Param("supplierId") UUID supplierId);

    @Query("""
            SELECT COUNT(i), COALESCE(SUM(i.totalPrice), 0)
            FROM OrderItem i
            WHERE i.supplierId = :supplierId
              AND i.createdAt >= :from
              AND i.createdAt < :to
            """)
    List<Object[]> countAndRevenueBySupplierId(
            @Param("supplierId") UUID supplierId,
            @Param("from") Instant from,
            @Param("to") Instant to);

    @Query("""
            SELECT FUNCTION('date_trunc', 'month', i.createdAt), COUNT(i), COALESCE(SUM(i.totalPrice), 0)
            FROM OrderItem i
            WHERE i.supplierId = :supplierId
              AND i.createdAt >= :from
              AND i.createdAt < :to
            GROUP BY FUNCTION('date_trunc', 'month', i.createdAt)
            ORDER BY FUNCTION('date_trunc', 'month', i.createdAt)
            """)
    List<Object[]> monthlyStatsBySupplierId(
            @Param("supplierId") UUID supplierId,
            @Param("from") Instant from,
            @Param("to") Instant to);

    // ── Revenue reporting (bucketed by day/week/month/year) ──────────────────
    // "Revenue-counting" orders = paid orders that were not cancelled/failed,
    // i.e. status NOT IN (PENDING_PAYMENT, CANCELLED, FAILED). The bucket unit
    // ('day'|'week'|'month'|'year') is passed to Postgres date_trunc.
    //
    // These are native queries: date_trunc's unit is referenced once and the
    // result is grouped by ordinal position (GROUP BY 1). A JPQL FUNCTION()
    // form would emit the unit param twice (SELECT + GROUP BY) as two distinct
    // placeholders, which Postgres rejects as a non-matching GROUP BY expression.

    /** Buyology's own revenue: order items for platform-owned products (supplier_id IS NULL).
     *  Optional store filter (pass null storeId for all stores). */
    @Query(value = """
            SELECT date_trunc(:bucket, oi.created_at) AS period,
                   o.currency AS currency,
                   COUNT(DISTINCT oi.order_id) AS orders,
                   COALESCE(SUM(oi.total_price), 0) AS revenue
            FROM order_items oi
            JOIN orders o ON o.id = oi.order_id
            WHERE oi.supplier_id IS NULL
              AND oi.created_at >= :from
              AND oi.created_at < :to
              AND o.status NOT IN ('PENDING_PAYMENT', 'CANCELLED', 'FAILED')
              AND o.deleted_at IS NULL
              AND (CAST(:storeId AS uuid) IS NULL OR oi.store_id = CAST(:storeId AS uuid))
            GROUP BY 1, o.currency
            ORDER BY 1
            """, nativeQuery = true)
    List<Object[]> platformRevenueBuckets(
            @Param("bucket") String bucket,
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("storeId") String storeId);

    /** A single supplier's revenue, bucketed by the given unit. */
    @Query(value = """
            SELECT date_trunc(:bucket, oi.created_at) AS period,
                   o.currency AS currency,
                   COUNT(DISTINCT oi.order_id) AS orders,
                   COALESCE(SUM(oi.total_price), 0) AS revenue
            FROM order_items oi
            JOIN orders o ON o.id = oi.order_id
            WHERE oi.supplier_id = :supplierId
              AND oi.created_at >= :from
              AND oi.created_at < :to
              AND o.status NOT IN ('PENDING_PAYMENT', 'CANCELLED', 'FAILED')
              AND o.deleted_at IS NULL
            GROUP BY 1, o.currency
            ORDER BY 1
            """, nativeQuery = true)
    List<Object[]> supplierRevenueBuckets(
            @Param("supplierId") UUID supplierId,
            @Param("bucket") String bucket,
            @Param("from") Instant from,
            @Param("to") Instant to);

    /** Per-supplier revenue totals over a window — powers the all-suppliers overview. */
    @Query(value = """
            SELECT oi.supplier_id AS supplier_id,
                   o.currency AS currency,
                   COUNT(DISTINCT oi.order_id) AS orders,
                   COALESCE(SUM(oi.total_price), 0) AS revenue
            FROM order_items oi
            JOIN orders o ON o.id = oi.order_id
            WHERE oi.supplier_id IS NOT NULL
              AND oi.created_at >= :from
              AND oi.created_at < :to
              AND o.status NOT IN ('PENDING_PAYMENT', 'CANCELLED', 'FAILED')
              AND o.deleted_at IS NULL
            GROUP BY oi.supplier_id, o.currency
            ORDER BY 4 DESC
            """, nativeQuery = true)
    List<Object[]> supplierRevenueTotals(
            @Param("from") Instant from,
            @Param("to") Instant to);

    // ── Sales per product (admin "Sales & Orders") ───────────────────────────
    // The same sale-counting rules as the revenue queries above, line for line: the order's status
    // NOT IN (PENDING_PAYMENT, CANCELLED, FAILED), the order not trashed, the window on the order
    // item's created_at, the optional store filter on the item's store. Unlike the platform report it
    // is NOT limited to supplier_id IS NULL: this is a per-product view of everything sold, the
    // supplier products included. Gross line totals, in the order's own currency (one row per
    // currency, converted in Java exactly as RevenueService does); refunds are not netted here.

    /**
     * [product_id, currency, product_sku, units, orders, revenue] per product and order currency. The id
     * comes back as text (like platformOrderRows' order id) so its Java type never depends on the driver.
     */
    @Query(value = """
            SELECT CAST(oi.product_id AS text) AS product_id,
                   o.currency AS currency,
                   MAX(oi.product_sku) AS product_sku,
                   COALESCE(SUM(oi.quantity), 0) AS units,
                   COUNT(DISTINCT oi.order_id) AS orders,
                   COALESCE(SUM(oi.total_price), 0) AS revenue
            FROM order_items oi
            JOIN orders o ON o.id = oi.order_id
            WHERE oi.created_at >= :from
              AND oi.created_at < :to
              AND o.status NOT IN ('PENDING_PAYMENT', 'CANCELLED', 'FAILED')
              AND o.deleted_at IS NULL
              AND (CAST(:storeId AS uuid) IS NULL OR oi.store_id = CAST(:storeId AS uuid))
            GROUP BY oi.product_id, o.currency
            """, nativeQuery = true)
    List<Object[]> productSalesTotals(
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("storeId") String storeId);

    /** Distinct orders behind {@link #productSalesTotals} — an order with two products counts once. */
    @Query(value = """
            SELECT COUNT(DISTINCT oi.order_id)
            FROM order_items oi
            JOIN orders o ON o.id = oi.order_id
            WHERE oi.created_at >= :from
              AND oi.created_at < :to
              AND o.status NOT IN ('PENDING_PAYMENT', 'CANCELLED', 'FAILED')
              AND o.deleted_at IS NULL
              AND (CAST(:storeId AS uuid) IS NULL OR oi.store_id = CAST(:storeId AS uuid))
            """, nativeQuery = true)
    long countSalesOrders(
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("storeId") String storeId);

    // ── Refunds netted against revenue ───────────────────────────────────────
    // Refunds are counted from payment_refunds with status='SUCCESS' (money actually
    // returned via Paymob). This captures BOTH customer refund requests AND order-
    // cancellation auto-refunds (which create a PaymentRefund but no RefundRequest) —
    // a PENDING Paymob refund is not yet counted.
    //
    // The order-status filter below MUST match the revenue queries' exactly. Without it a
    // cancelled order's refund was subtracted from revenue the same order had never been allowed
    // to contribute (revenue excludes CANCELLED), so one cancelled-and-refunded order dragged a
    // month's net BELOW zero — AED 999 gross against AED 1,039 of refunds. Refunds on live orders
    // (a return on a DELIVERED order) still count: there is no separate refunded status, so those
    // orders stay inside the filter. A scope's (platform or one supplier)
    // share is allocated proportionally to its items' value: refund_amount *
    // scope_item_total / order_total, bucketed by order item created_at.

    /** Platform (supplier_id IS NULL) refund allocation, bucketed. Optional store filter. */
    @Query(value = """
            SELECT date_trunc(:bucket, oi.created_at) AS period,
                   COALESCE(SUM(pr.amount * oi.total_price / NULLIF(o.total_amount, 0)), 0) AS refunded
            FROM order_items oi
            JOIN orders o ON o.id = oi.order_id
            JOIN payment_transactions pt ON pt.app_order_id = o.id
            JOIN payment_refunds pr ON pr.transaction_id = pt.id AND pr.status = 'SUCCESS'
            WHERE oi.supplier_id IS NULL
              AND oi.created_at >= :from
              AND oi.created_at < :to
              AND o.status NOT IN ('PENDING_PAYMENT', 'CANCELLED', 'FAILED')
              AND o.deleted_at IS NULL
              AND (CAST(:storeId AS uuid) IS NULL OR oi.store_id = CAST(:storeId AS uuid))
            GROUP BY 1
            ORDER BY 1
            """, nativeQuery = true)
    List<Object[]> platformRefundBuckets(
            @Param("bucket") String bucket,
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("storeId") String storeId);

    /** A single supplier's refund allocation, bucketed. */
    @Query(value = """
            SELECT date_trunc(:bucket, oi.created_at) AS period,
                   COALESCE(SUM(pr.amount * oi.total_price / NULLIF(o.total_amount, 0)), 0) AS refunded
            FROM order_items oi
            JOIN orders o ON o.id = oi.order_id
            JOIN payment_transactions pt ON pt.app_order_id = o.id
            JOIN payment_refunds pr ON pr.transaction_id = pt.id AND pr.status = 'SUCCESS'
            WHERE oi.supplier_id = :supplierId
              AND oi.created_at >= :from
              AND oi.created_at < :to
              AND o.status NOT IN ('PENDING_PAYMENT', 'CANCELLED', 'FAILED')
              AND o.deleted_at IS NULL
            GROUP BY 1
            ORDER BY 1
            """, nativeQuery = true)
    List<Object[]> supplierRefundBuckets(
            @Param("supplierId") UUID supplierId,
            @Param("bucket") String bucket,
            @Param("from") Instant from,
            @Param("to") Instant to);

    /** Per-supplier refund allocation totals over a window — for the all-suppliers overview. */
    @Query(value = """
            SELECT oi.supplier_id AS supplier_id,
                   COALESCE(SUM(pr.amount * oi.total_price / NULLIF(o.total_amount, 0)), 0) AS refunded
            FROM order_items oi
            JOIN orders o ON o.id = oi.order_id
            JOIN payment_transactions pt ON pt.app_order_id = o.id
            JOIN payment_refunds pr ON pr.transaction_id = pt.id AND pr.status = 'SUCCESS'
            WHERE oi.supplier_id IS NOT NULL
              AND oi.created_at >= :from
              AND oi.created_at < :to
              AND o.status NOT IN ('PENDING_PAYMENT', 'CANCELLED', 'FAILED')
              AND o.deleted_at IS NULL
            GROUP BY oi.supplier_id
            """, nativeQuery = true)
    List<Object[]> supplierRefundTotals(
            @Param("from") Instant from,
            @Param("to") Instant to);

    // ── Order-level revenue rows (one row per order, not bucketed) ───────────
    // gross = scope's item total on the order; refunded = order's PAID refunds
    // allocated to the scope by item-value share; net is computed in Java.

    /** Platform (supplier_id IS NULL) revenue, one row per order. Optional store filter. */
    @Query(value = """
            SELECT CAST(o.id AS text) AS order_id,
                   MIN(oi.created_at) AS created_at,
                   o.currency AS currency,
                   SUM(oi.total_price) AS gross,
                   COALESCE((SELECT COALESCE(SUM(pr.amount), 0)
                             FROM payment_refunds pr
                             JOIN payment_transactions pt ON pt.id = pr.transaction_id
                             WHERE pt.app_order_id = o.id AND pr.status = 'SUCCESS'), 0)
                       * SUM(oi.total_price) / NULLIF(o.total_amount, 0) AS refunded
            FROM order_items oi
            JOIN orders o ON o.id = oi.order_id
            WHERE oi.supplier_id IS NULL
              AND oi.created_at >= :from
              AND oi.created_at < :to
              AND o.status NOT IN ('PENDING_PAYMENT', 'CANCELLED', 'FAILED')
              AND o.deleted_at IS NULL
              AND (CAST(:storeId AS uuid) IS NULL OR oi.store_id = CAST(:storeId AS uuid))
            GROUP BY o.id, o.total_amount, o.currency
            ORDER BY MIN(oi.created_at) DESC
            """, nativeQuery = true)
    List<Object[]> platformOrderRows(
            @Param("from") Instant from,
            @Param("to") Instant to,
            @Param("storeId") String storeId);

    /** A single supplier's revenue, one row per order. */
    @Query(value = """
            SELECT CAST(o.id AS text) AS order_id,
                   MIN(oi.created_at) AS created_at,
                   o.currency AS currency,
                   SUM(oi.total_price) AS gross,
                   COALESCE((SELECT COALESCE(SUM(pr.amount), 0)
                             FROM payment_refunds pr
                             JOIN payment_transactions pt ON pt.id = pr.transaction_id
                             WHERE pt.app_order_id = o.id AND pr.status = 'SUCCESS'), 0)
                       * SUM(oi.total_price) / NULLIF(o.total_amount, 0) AS refunded
            FROM order_items oi
            JOIN orders o ON o.id = oi.order_id
            WHERE oi.supplier_id = :supplierId
              AND oi.created_at >= :from
              AND oi.created_at < :to
              AND o.status NOT IN ('PENDING_PAYMENT', 'CANCELLED', 'FAILED')
              AND o.deleted_at IS NULL
            GROUP BY o.id, o.total_amount, o.currency
            ORDER BY MIN(oi.created_at) DESC
            """, nativeQuery = true)
    List<Object[]> supplierOrderRows(
            @Param("supplierId") UUID supplierId,
            @Param("from") Instant from,
            @Param("to") Instant to);

    /**
     * Items owed to a supplier that are not yet locked into a non-rejected payout
     * request and whose order has been delivered and is not under an active refund
     * request. Used to compute the supplier's currently-owed payout amount.
     *
     * <p>Delivered is not the same as paid for, so the money has to have arrived as well: this is
     * {@code Order.isMoneyCollected()} in JPQL. Without it a parcel delivered on an unpaid order paid
     * its supplier out of nothing, and a delivered cash order paid out before anyone had banked the
     * cash. The B2B clause is for bank transfers verified before that flow stamped paidAt: the quote
     * row is the record of those, and they must stay payable.
     */
    @Query("""
            SELECT i FROM OrderItem i JOIN i.order o
            WHERE i.supplierId = :supplierId
              AND o.status = com.buyology.ecommerce.order.domain.enums.OrderStatus.DELIVERED
              AND (
                  (o.paymentMethod = com.buyology.ecommerce.order.domain.enums.OrderPaymentMethod.CASH_ON_DELIVERY
                      AND o.codCollectedAt IS NOT NULL)
                  OR ((o.paymentMethod IS NULL
                          OR o.paymentMethod <> com.buyology.ecommerce.order.domain.enums.OrderPaymentMethod.CASH_ON_DELIVERY)
                      AND (o.paidAt IS NOT NULL
                          OR EXISTS (
                              SELECT 1 FROM com.buyology.ecommerce.b2b.quote.domain.B2bQuote q
                              WHERE q.orderId = o.id AND q.paymentVerifiedAt IS NOT NULL))))
              AND NOT EXISTS (
                  SELECT 1 FROM com.buyology.ecommerce.payout.domain.PayoutRequestOrderItem proi,
                         com.buyology.ecommerce.payout.domain.PayoutRequest pr
                  WHERE proi.orderItemId = i.id
                    AND proi.payoutRequestId = pr.id
                    AND pr.status <> com.buyology.ecommerce.payout.enums.PayoutRequestStatus.REJECTED)
              AND NOT EXISTS (
                  SELECT 1 FROM com.buyology.ecommerce.refund.domain.RefundRequest rr
                  WHERE rr.orderId = o.id
                    AND rr.status <> com.buyology.ecommerce.refund.enums.RefundRequestStatus.REJECTED
                    AND rr.status <> com.buyology.ecommerce.refund.enums.RefundRequestStatus.FAILED)
            """)
    List<OrderItem> findPayoutEligibleBySupplierId(@Param("supplierId") UUID supplierId);
}
