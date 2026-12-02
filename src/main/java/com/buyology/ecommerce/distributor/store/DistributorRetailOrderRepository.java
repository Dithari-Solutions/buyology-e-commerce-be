package com.buyology.ecommerce.distributor.store;

import com.buyology.ecommerce.order.domain.Order;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.UUID;

/**
 * The storefront's retail orders as a distributor's region store sees them: orders with at least one line of
 * that store. Online orders still waiting for their payment are left out (nothing to fulfil yet, and a
 * customer's abandoned checkout is none of the distributor's business); cash orders are included from the
 * start because they are packed before they are paid. Read-only: status changes go through OrderService.
 */
public interface DistributorRetailOrderRepository extends Repository<Order, UUID> {

    String WHERE = """
            WHERE o.deleted_at IS NULL
              AND EXISTS (SELECT 1 FROM order_items i WHERE i.order_id = o.id AND i.store_id = :storeId)
              AND (o.status <> 'PENDING_PAYMENT' OR o.payment_method = 'CASH_ON_DELIVERY')
              AND o.status IN (:statuses)
              AND (:q = ''
                   OR CAST(o.id AS text) LIKE :idPrefix
                   OR LOWER(COALESCE(o.recipient_first_name, '') || ' ' || COALESCE(o.recipient_last_name, '')) LIKE :like
                   OR COALESCE(o.recipient_phone, '') LIKE :like)
            """;

    /** {@code q} is "" for no search; {@code idPrefix} is the lower-case id prefix pattern, {@code like} "%q%". */
    @Query(value = "SELECT o.* FROM orders o " + WHERE + " ORDER BY o.created_at DESC",
           countQuery = "SELECT COUNT(*) FROM orders o " + WHERE,
           nativeQuery = true)
    Page<Order> findForStore(@Param("storeId") UUID storeId, @Param("statuses") Collection<String> statuses,
                             @Param("q") String q, @Param("idPrefix") String idPrefix, @Param("like") String like,
                             Pageable pageable);
}
