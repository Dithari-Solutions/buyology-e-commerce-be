package com.buyology.ecommerce.distributor.store;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorStoreStockRepository extends JpaRepository<DistributorStoreStock, UUID> {

    Optional<DistributorStoreStock> findByStoreProductId(UUID storeProductId);

    Optional<DistributorStoreStock> findByStoreProductIdAndCompanyId(UUID storeProductId, UUID companyId);

    List<DistributorStoreStock> findByCompanyIdOrderByNameAsc(UUID companyId);

    /** The company stocking the listings of a store, by product, for the storefront and order views. */
    List<DistributorStoreStock> findByStoreIdAndProductIdIn(UUID storeId, Collection<UUID> productIds);

    boolean existsByStoreId(UUID storeId);

    /**
     * What the store's retail orders did with its own units, per product: {@code [productId, sold, reserved]}.
     * Only lines that took the store's own count (V84) are counted. Sold = in an order that was paid, or is a
     * cash order, and was neither cancelled nor given back (a return puts the units back on the shelf and
     * stamps stock_restored_at). Reserved = held by an online order still waiting for its payment.
     */
    @Query(value = """
            SELECT oi.product_id,
                   COALESCE(SUM(CASE WHEN o.status = 'PENDING_PAYMENT'
                                          AND COALESCE(o.payment_method, 'ONLINE') = 'ONLINE' THEN 0
                                     ELSE oi.quantity END), 0) AS sold,
                   COALESCE(SUM(CASE WHEN o.status = 'PENDING_PAYMENT'
                                          AND COALESCE(o.payment_method, 'ONLINE') = 'ONLINE' THEN oi.quantity
                                     ELSE 0 END), 0) AS reserved
            FROM order_items oi
            JOIN orders o ON o.id = oi.order_id
            WHERE oi.store_id = :storeId
              AND oi.product_id IN (:productIds)
              AND oi.store_stock_taken = TRUE
              AND o.status <> 'CANCELLED'
              AND o.stock_restored_at IS NULL
              AND o.deleted_at IS NULL
            GROUP BY oi.product_id
            """, nativeQuery = true)
    List<Object[]> retailUnitsByProduct(@Param("storeId") UUID storeId,
                                        @Param("productIds") Collection<UUID> productIds);
}
