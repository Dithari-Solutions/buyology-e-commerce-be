package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Read-only order figures the programme needs (purchases per period, item codes bought). Kept apart from
 * checkpoint 1's DistributorOrderRepository so this part adds no line to it.
 */
public interface ProgrammeOrderQueries extends Repository<DistributorOrder, UUID> {

    /** {@code [orderCount, sum(subtotal)]} of the company's counted orders created in [from, to). */
    @Query("SELECT COUNT(o), COALESCE(SUM(o.subtotal), 0) FROM DistributorOrder o WHERE o.companyId = :companyId "
            + "AND o.status IN :statuses AND o.createdAt >= :from AND o.createdAt < :to")
    List<Object[]> totals(@Param("companyId") UUID companyId, @Param("statuses") Collection<DistributorOrderStatus> statuses,
                          @Param("from") Instant from, @Param("to") Instant to);

    /** {@code [itemCode, sum(units * rate)]} over the same orders: the value per ERPNext item, packages opened up. */
    @Query("SELECT u.itemCode, SUM(u.units * u.rate) FROM DistributorOrderUnit u, DistributorOrder o "
            + "WHERE o.id = u.orderId AND o.companyId = :companyId AND o.status IN :statuses "
            + "AND o.createdAt >= :from AND o.createdAt < :to GROUP BY u.itemCode")
    List<Object[]> unitValues(@Param("companyId") UUID companyId, @Param("statuses") Collection<DistributorOrderStatus> statuses,
                              @Param("from") Instant from, @Param("to") Instant to);

    /** Item codes the company has received or still has on order (for the sell-out editor's SKU list). */
    @Query("SELECT DISTINCT u.itemCode FROM DistributorOrderUnit u, DistributorOrder o "
            + "WHERE o.id = u.orderId AND o.companyId = :companyId AND o.status IN :statuses")
    List<String> itemCodes(@Param("companyId") UUID companyId, @Param("statuses") Collection<DistributorOrderStatus> statuses);
}
