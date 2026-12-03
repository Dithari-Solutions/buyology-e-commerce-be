package com.buyology.ecommerce.revenue.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Units and revenue per product over a date window — the admin "Sales &amp; Orders" page.
 *
 * <p>Amounts are gross line totals (what the customer paid for the items), converted to
 * {@code currency}; refunds are not netted. {@code totalOrders} counts distinct orders, so an order
 * holding two products counts once here but once under each product.
 */
public record ProductSalesReportResponse(
        LocalDate from,
        LocalDate to,
        String currency,
        long totalOrders,
        long totalUnits,
        BigDecimal totalRevenue,
        List<ProductSalesRow> products) {

    /**
     * One product's sales. {@code sku} is the product's current SKU, or the SKU recorded on the order
     * lines when the product no longer exists; {@code title} and {@code categoryId} are null then.
     */
    public record ProductSalesRow(
            UUID productId,
            String sku,
            String title,
            UUID categoryId,
            long unitsSold,
            long orders,
            BigDecimal revenue) {
    }
}
