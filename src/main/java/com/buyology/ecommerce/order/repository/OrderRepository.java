package com.buyology.ecommerce.order.repository;

import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.enums.DeliveryMethod;
import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import java.time.Instant;
public interface OrderRepository extends JpaRepository<Order, UUID> {

    @Query("""
            SELECT o FROM Order o
            WHERE o.status = com.buyology.ecommerce.order.domain.enums.OrderStatus.PENDING_PAYMENT
              AND o.createdAt < :cutoff
              AND EXISTS (SELECT t.id FROM PaymentTransaction t
                          WHERE t.appOrderId = o.id
                            AND t.status = com.buyology.ecommerce.payment.enums.PaymentStatus.SUCCESS)
            ORDER BY o.createdAt ASC
            """)
    List<Order> findPendingWithSuccessfulPayment(@Param("cutoff") Instant cutoff, Pageable pageable);


    Page<Order> findAllByUserId(UUID userId, Pageable pageable);

    Page<Order> findAll(Pageable pageable);

    Page<Order> findAllByStatus(OrderStatus status, Pageable pageable);

    Page<Order> findAllByDeliveryMethod(DeliveryMethod deliveryMethod, Pageable pageable);

    Page<Order> findAllByStatusAndDeliveryMethod(OrderStatus status, DeliveryMethod deliveryMethod, Pageable pageable);

    List<Order> findAllByCourierUserIdAndDeliveryMethod(UUID courierUserId, DeliveryMethod deliveryMethod);

    Optional<Order> findByIdAndUserId(UUID id, UUID userId);

    boolean existsByIdAndUserId(UUID id, UUID userId);

    Optional<Order> findByDeliveryOrderId(UUID deliveryOrderId);

    // Idempotency for createOrder: detect an order already produced from this cart so a
    // re-entered checkout (e.g. app killed mid-payment, then re-paid) reuses it instead
    // of creating a duplicate order + charge.
    Optional<Order> findFirstByCartIdAndStatusIn(UUID cartId, List<OrderStatus> statuses);

    /**
     * Every order this cart has produced that is still payable or paid, newest first.
     *
     * <p>createOrder classifies ALL of them, not just the newest: a bug or a race that left two
     * PENDING_PAYMENT orders on one cart would otherwise keep the older one forever invisible,
     * holding its stock and its promo claim.
     */
    List<Order> findAllByCartIdAndStatusInOrderByCreatedAtDesc(UUID cartId, List<OrderStatus> statuses);

    List<Order> findAllByUserIdAndStatusOrderByCreatedAtDesc(UUID userId, OrderStatus status);

    /**
     * The admin order list. {@code createdFrom} (inclusive) and {@code createdBefore} (exclusive) bound
     * the order's creation time; the caller passes far-past/far-future instants for an open end, so
     * no temporal parameter is ever bound as NULL.
     *
     * <p>{@code q} is lower case and trimmed, or {@code ""} for no search (never NULL, for the same
     * reason). It matches the start of the order id (the dashboard shows its first 8 characters as the
     * order number), the recipient's name or phone on the order, and the customer's account name,
     * sign-in email or profile phone — each as a substring, case ignored.
     */
    @Query("SELECT DISTINCT o FROM Order o JOIN o.items i " +
           "WHERE (:status IS NULL OR o.status = :status) " +
           "AND (:deliveryMethod IS NULL OR o.deliveryMethod = :deliveryMethod) " +
           "AND (:storeId IS NULL OR i.storeId = :storeId) " +
           "AND (:supplierId IS NULL OR i.supplierId = :supplierId) " +
           "AND o.createdAt >= :createdFrom " +
           "AND o.createdAt < :createdBefore " +
           "AND (:q = '' " +
           "     OR LOWER(CAST(o.id AS String)) LIKE CONCAT(:q, '%') " +
           "     OR LOWER(CONCAT(COALESCE(o.recipientFirstName, ''), ' ', COALESCE(o.recipientLastName, ''))) " +
           "          LIKE CONCAT('%', :q, '%') " +
           "     OR COALESCE(o.recipientPhone, '') LIKE CONCAT('%', :q, '%') " +
           "     OR EXISTS (SELECT 1 FROM Users u WHERE u.id = o.userId " +
           "                AND LOWER(CONCAT(COALESCE(u.firstName, ''), ' ', COALESCE(u.lastName, ''))) " +
           "                    LIKE CONCAT('%', :q, '%')) " +
           "     OR EXISTS (SELECT 1 FROM AuthCredentials c WHERE c.userId = o.userId " +
           "                AND LOWER(c.email) LIKE CONCAT('%', :q, '%')) " +
           "     OR EXISTS (SELECT 1 FROM UserProfiles up WHERE up.user.id = o.userId " +
           "                AND up.phoneNumber LIKE CONCAT('%', :q, '%')))")
    Page<Order> findAllWithFilters(@Param("status") OrderStatus status,
                                   @Param("deliveryMethod") DeliveryMethod deliveryMethod,
                                   @Param("storeId") UUID storeId,
                                   @Param("supplierId") UUID supplierId,
                                   @Param("createdFrom") Instant createdFrom,
                                   @Param("createdBefore") Instant createdBefore,
                                   @Param("q") String q,
                                   Pageable pageable);

    /** Orders that contain at least one item belonging to the given supplier. */
    @Query("SELECT DISTINCT o FROM Order o JOIN o.items i " +
           "WHERE i.supplierId = :supplierId " +
           "AND (:status IS NULL OR o.status = :status)")
    Page<Order> findBySupplierId(@Param("supplierId") UUID supplierId,
                                 @Param("status") OrderStatus status,
                                 Pageable pageable);

    // ── Quiqup delivery dispatch ─────────────────────────────────────────────

    /**
     * Paid orders Quiqup never accepted: no quiqup_order_id, paid long enough ago that an in-flight
     * attempt has had its chance, and recent enough to still be worth delivering.
     *
     * <p>The horizon matters. Without it a permanently unmappable order — one spanning two stores,
     * say — is retried every five minutes forever, and the log noise buries the orders a retry
     * could actually save.
     *
     * <p>The horizon is measured from {@code updatedAt}, not {@code createdAt} — "recently active",
     * not "recently created". A CASH order is the case that forces this: it stays PENDING_PAYMENT
     * until somebody packs it, which can be days after it was placed, and a createdAt horizon put
     * every one of those outside the window before it ever became dispatchable. So a cash order packed
     * on Thursday for a Monday checkout would never be picked up, and nobody would be told. The lower
     * bound stays on createdAt, because that one is a grace period for a brand-new order the event
     * listener is already handling.
     *
     * <p>An order whose automatic retries have stopped is left out: Quiqup rejected the job itself,
     * a create may have gone through unanswered, or the attempts ran out. Sending it again unchanged
     * either fails the same way or books a second courier, so it waits for an admin.
     */
    @Query("""
            SELECT o FROM Order o
            WHERE o.quiqupOrderId IS NULL
              AND o.quiqupDispatchStoppedAt IS NULL
              AND o.status IN (com.buyology.ecommerce.order.domain.enums.OrderStatus.PAID,
                               com.buyology.ecommerce.order.domain.enums.OrderStatus.PACKAGING)
              AND o.deliveryMethod = com.buyology.ecommerce.order.domain.enums.DeliveryMethod.REGULAR
              AND o.createdAt < :olderThan
              AND o.updatedAt > :horizon
            ORDER BY o.createdAt ASC
            """)
    List<Order> findUndispatchedQuiqupOrders(@Param("olderThan") Instant olderThan,
                                             @Param("horizon") Instant horizon,
                                             org.springframework.data.domain.Pageable pageable);

    /**
     * Claims one order for dispatch, atomically. Returns 1 to the single winner, 0 to everyone else.
     *
     * <p>This is the whole cluster-safety story for dispatch. The condition and the write happen in
     * one statement, so two replicas racing the same order cannot both pass it — the database
     * serialises them and the loser sees 0 rows affected and stops. Checking a field and then
     * writing it would leave exactly the gap this closes, and that gap is the width of an HTTP call
     * to Quiqup.
     *
     * <p>A claim older than {@code staleBefore} is reclaimable so an instance that died mid-call
     * does not strand the order; the window must exceed the Quiqup request timeout, or a slow call
     * could be dispatched twice by the very mechanism meant to prevent it.
     */
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE Order o SET o.quiqupDispatchClaimedAt = :now
            WHERE o.id = :orderId
              AND o.quiqupOrderId IS NULL
              AND o.status IN (com.buyology.ecommerce.order.domain.enums.OrderStatus.PAID,
                               com.buyology.ecommerce.order.domain.enums.OrderStatus.PACKAGING)
              AND (o.quiqupDispatchClaimedAt IS NULL OR o.quiqupDispatchClaimedAt < :staleBefore)
            """)
    int claimForQuiqupDispatch(@Param("orderId") UUID orderId,
                               @Param("now") Instant now,
                               @Param("staleBefore") Instant staleBefore);

    /**
     * Claims one release call for an order's Quiqup job: moves the attempt counter from
     * {@code expected} to {@code expected + 1}, and returns 1 only to the caller that did.
     *
     * <p>A compare-and-set on the counter rather than a timestamp claim, because a release needs no
     * lock held across the call: repeating it is harmless (the same job, the same state). What it
     * does stop is both replicas' sweeps calling Quiqup for the same order every pass.
     *
     * <p>The status is checked here, in the same statement, and not only by the caller: an order
     * cancelled between the caller reading it and this claim must not have a courier summoned.
     * PAID qualifies only when {@code evenWhenPaid} — the auto-ready setting.
     */
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE Order o SET o.quiqupReleaseAttempts = :expected + 1
            WHERE o.id = :orderId
              AND o.quiqupOrderId IS NOT NULL
              AND o.quiqupReleasedAt IS NULL
              AND COALESCE(o.quiqupReleaseAttempts, 0) = :expected
              AND (o.status = com.buyology.ecommerce.order.domain.enums.OrderStatus.PACKAGING
                   OR (:evenWhenPaid = true
                       AND o.status = com.buyology.ecommerce.order.domain.enums.OrderStatus.PAID))
            """)
    int claimQuiqupRelease(@Param("orderId") UUID orderId, @Param("expected") int expected,
                           @Param("evenWhenPaid") boolean evenWhenPaid);

    /**
     * Packed orders whose Quiqup job was never released — the release sweep's worklist.
     *
     * <p>Releasing normally happens the moment an order reaches PACKAGING; this catches the ones
     * where that call failed or never ran. Both bounds are on {@code updatedAt}: every failed
     * attempt saves the order, so {@code olderThan} spaces the retries out, and {@code horizon}
     * ignores orders nobody has touched for days.
     */
    @Query("""
            SELECT o FROM Order o
            WHERE o.status = com.buyology.ecommerce.order.domain.enums.OrderStatus.PACKAGING
              AND o.quiqupOrderId IS NOT NULL
              AND o.quiqupReleasedAt IS NULL
              AND COALESCE(o.quiqupReleaseAttempts, 0) < :maxAttempts
              AND o.updatedAt < :olderThan
              AND o.updatedAt > :horizon
            ORDER BY o.updatedAt ASC
            """)
    List<Order> findUnreleasedQuiqupOrders(@Param("maxAttempts") int maxAttempts,
                                           @Param("olderThan") Instant olderThan,
                                           @Param("horizon") Instant horizon,
                                           org.springframework.data.domain.Pageable pageable);

    /**
     * Releases a claim after a failed attempt, so the retry job can pick the order up immediately
     * rather than waiting out the stale window.
     */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Order o SET o.quiqupDispatchClaimedAt = NULL WHERE o.id = :orderId AND o.quiqupOrderId IS NULL")
    int releaseQuiqupDispatchClaim(@Param("orderId") UUID orderId);

    // ── Quiqup cancel ────────────────────────────────────────────────────────

    /**
     * Wins the right to talk to Quiqup about cancelling this order's job.
     *
     * <p>Condition and write are one statement, so two replicas cannot both pass it — the same
     * shape as {@link #claimForQuiqupDispatch} and for the same reason. {@code staleBefore} must
     * comfortably exceed the Quiqup request timeout: a claim expiring while the call is still in
     * flight would let the retry fire a second cancel, which is harmless at Quiqup but races the
     * refund gate.
     */
    @Modifying(clearAutomatically = true)
    @Query("""
            UPDATE Order o SET o.quiqupCancelClaimedAt = :now
            WHERE o.id = :orderId
              AND o.quiqupOrderId IS NOT NULL
              AND (o.quiqupCancelStatus IS NULL OR o.quiqupCancelStatus IN ('PENDING', 'UNCONFIRMED'))
              AND (o.quiqupCancelClaimedAt IS NULL OR o.quiqupCancelClaimedAt < :staleBefore)
            """)
    int claimForQuiqupCancel(@Param("orderId") UUID orderId,
                             @Param("now") Instant now,
                             @Param("staleBefore") Instant staleBefore);

    /**
     * Cancelled orders whose Quiqup job is not yet confirmed stopped — the retry job's worklist.
     *
     * <p>Bounded by {@code horizon} (quiqup.cancel.deadline-minutes): past it a courier is not
     * waiting on us any more and the case has already been escalated to a human.
     */
    @Query("""
            SELECT o FROM Order o
            WHERE o.status = com.buyology.ecommerce.order.domain.enums.OrderStatus.CANCELLED
              AND o.quiqupOrderId IS NOT NULL
              AND o.quiqupCancelStatus IN ('PENDING', 'UNCONFIRMED')
              AND o.cancelledAt > :horizon
            ORDER BY o.cancelledAt ASC
            """)
    List<Order> findOrdersNeedingQuiqupCancel(@Param("horizon") Instant horizon, Pageable pageable);

    /** Hands the cancel claim back after an attempt, so a retry need not wait out the stale window. */
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Order o SET o.quiqupCancelClaimedAt = NULL WHERE o.id = :orderId")
    int releaseQuiqupCancelClaim(@Param("orderId") UUID orderId);

    /** Resolve an inbound Quiqup webhook back to the order it concerns. */
    Optional<Order> findByQuiqupOrderId(String quiqupOrderId);

    /**
     * Orders whose id falls in a range, which is what a "BUY-XXXXXXXX" reference names.
     *
     * <p>Only for resolving the reference we hand Quiqup, which carries the first eight characters
     * of the order id. A range rather than a text match: it uses the primary key, and a value from
     * outside cannot widen it. Returning a list on purpose: the caller treats an ambiguous prefix as
     * no match instead of moving whichever order happened to sort first.
     */
    List<Order> findByIdBetween(UUID first, UUID last);

    // ── Trash ─────────────────────────────────────────────────────────────────
    // Every method here is a NATIVE query on purpose: the @SQLRestriction on Order hides deleted
    // rows from all Hibernate-generated SQL, which is exactly what these need to see past.

    /** Move an order to the trash. Returns 0 if it was already there. */
    @Modifying
    @Query(value = """
            UPDATE orders SET deleted_at = :at, deleted_by = :by
            WHERE id = :id AND deleted_at IS NULL
            """, nativeQuery = true)
    int softDelete(@Param("id") UUID id, @Param("by") UUID by, @Param("at") Instant at);

    /** Restore an order from the trash. Returns 0 if it was not in the trash. */
    @Modifying
    @Query(value = """
            UPDATE orders SET deleted_at = NULL, deleted_by = NULL
            WHERE id = :id AND deleted_at IS NOT NULL
            """, nativeQuery = true)
    int restoreDeleted(@Param("id") UUID id);

    /** The trash, newest deletion first. */
    @Query(value = """
            SELECT id, deleted_at, deleted_by, status, total_amount, currency, created_at
            FROM orders
            WHERE deleted_at IS NOT NULL
            ORDER BY deleted_at DESC
            LIMIT :limit OFFSET :offset
            """, nativeQuery = true)
    List<Object[]> findTrashed(@Param("limit") int limit, @Param("offset") int offset);

    @Query(value = "SELECT COUNT(*) FROM orders WHERE deleted_at IS NOT NULL", nativeQuery = true)
    long countTrashed();

    /**
     * Orders whose 30 days are up. Orders with a settled payment are deliberately excluded — see
     * OrderService.purgeExpiredTrash for why a background job must not destroy the record of an
     * order someone actually paid for.
     */
    @Query(value = """
            SELECT o.id FROM orders o
            WHERE o.deleted_at IS NOT NULL
              AND o.deleted_at < :cutoff
              AND NOT EXISTS (
                    SELECT 1 FROM payment_transactions pt
                    WHERE pt.app_order_id = o.id AND pt.status = 'SUCCESS')
            LIMIT :limit
            """, nativeQuery = true)
    List<UUID> findPurgeableTrash(@Param("cutoff") Instant cutoff, @Param("limit") int limit);

    /** Does this order exist AT ALL, trashed or not? Used where a missing row would raise an alarm. */
    @Query(value = "SELECT EXISTS(SELECT 1 FROM orders WHERE id = :id)", nativeQuery = true)
    boolean existsIncludingTrash(@Param("id") UUID id);

    // A native DELETE bypasses the JPA cascade, so the children go first and explicitly.
    @Modifying
    @Query(value = "DELETE FROM order_tracking_events WHERE order_id IN (:ids)", nativeQuery = true)
    void purgeTrackingEvents(@Param("ids") List<UUID> ids);

    @Modifying
    @Query(value = "DELETE FROM order_items WHERE order_id IN (:ids)", nativeQuery = true)
    void purgeItems(@Param("ids") List<UUID> ids);

    @Modifying
    @Query(value = "DELETE FROM orders WHERE id IN (:ids)", nativeQuery = true)
    int purgeOrders(@Param("ids") List<UUID> ids);
}
