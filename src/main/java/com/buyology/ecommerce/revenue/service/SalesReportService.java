package com.buyology.ecommerce.revenue.service;

import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.buyology.ecommerce.order.repository.OrderItemRepository;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.product.repository.ProductTranslationRepository;
import com.buyology.ecommerce.revenue.dto.ProductSalesReportResponse;
import com.buyology.ecommerce.revenue.dto.ProductSalesReportResponse.ProductSalesRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Sales per product for the admin "Sales &amp; Orders" page.
 *
 * <p>Counts a sale exactly the way {@link RevenueService} does, so the two pages cannot disagree about
 * which orders happened: order status not PENDING_PAYMENT, CANCELLED or FAILED; trashed orders left out;
 * the window on the order item's creation time with whole UTC days, {@code to} inclusive; every amount
 * converted from the order's currency to AED with the live rate, falling back to the raw amount when no
 * rate is available. Revenue is the gross line total — what the customer paid for those items — with
 * refunds not netted. Unlike the platform revenue report this is not limited to Dithari's own
 * (supplier-less) products: it lists everything that sold.
 */
@Service
public class SalesReportService {

    /** All figures are reported in this currency — the revenue report's. */
    static final String REPORT_CURRENCY = "AED";

    /** Longest window one request may ask for, in days, both ends included. */
    static final int MAX_RANGE_DAYS = 366;

    private final OrderItemRepository orderItemRepository;
    private final ProductRepository productRepository;
    private final ProductTranslationRepository translationRepository;
    private final CurrencyExchangeService currencyExchangeService;

    public SalesReportService(OrderItemRepository orderItemRepository,
                              ProductRepository productRepository,
                              ProductTranslationRepository translationRepository,
                              CurrencyExchangeService currencyExchangeService) {
        this.orderItemRepository = orderItemRepository;
        this.productRepository = productRepository;
        this.translationRepository = translationRepository;
        this.currencyExchangeService = currencyExchangeService;
    }

    /**
     * @param from    first day, inclusive (UTC)
     * @param to      last day, inclusive (UTC)
     * @param storeId only that store's order lines; null for every store
     * @param lang    language of the product titles
     * @throws IllegalArgumentException (400) when a date is missing, {@code from} is after {@code to},
     *                                  or the window is longer than {@value #MAX_RANGE_DAYS} days
     */
    @Transactional(readOnly = true)
    public ProductSalesReportResponse productSales(LocalDate from, LocalDate to, UUID storeId, String lang) {
        if (from == null || to == null) {
            throw new IllegalArgumentException("from and to are required (YYYY-MM-DD)");
        }
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("from must not be after to");
        }
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_RANGE_DAYS) {
            throw new IllegalArgumentException("The date range can be at most " + MAX_RANGE_DAYS + " days");
        }
        Instant fromI = from.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant toI = to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();   // exclusive
        String store = storeId != null ? storeId.toString() : null;

        // Rows arrive per [product, currency]; fold the currencies into one AED figure per product.
        Map<UUID, Accumulator> byProduct = new LinkedHashMap<>();
        for (Object[] row : orderItemRepository.productSalesTotals(fromI, toI, store)) {
            UUID productId = asUuid(row[0]);
            Accumulator acc = byProduct.computeIfAbsent(productId, k -> new Accumulator());
            if (acc.snapshotSku == null && row[2] != null) {
                acc.snapshotSku = row[2].toString();
            }
            acc.units += asLong(row[3]);
            // An order has one currency, so its lines fall in exactly one row: these add up exactly.
            acc.orders += asLong(row[4]);
            acc.revenue = acc.revenue.add(toReportCurrency(asDecimal(row[5]), (String) row[1]));
        }
        long totalOrders = orderItemRepository.countSalesOrders(fromI, toI, store);

        List<UUID> productIds = byProduct.keySet().stream().filter(java.util.Objects::nonNull).toList();
        Map<UUID, Product> products = new HashMap<>();
        Map<UUID, String> titles = new HashMap<>();
        if (!productIds.isEmpty()) {
            for (Product p : productRepository.findAllById(productIds)) {
                products.put(p.getId(), p);
            }
            String language = (lang == null || lang.isBlank()) ? "EN" : lang.trim();
            for (Object[] row : translationRepository.findTitleRowsByProductIds(productIds)) {
                if (row[0] instanceof UUID id && row[1] instanceof String rowLang
                        && language.equalsIgnoreCase(rowLang)) {
                    titles.putIfAbsent(id, (String) row[2]);
                }
            }
        }

        List<ProductSalesRow> rows = new ArrayList<>();
        long totalUnits = 0;
        BigDecimal totalRevenue = BigDecimal.ZERO;
        for (Map.Entry<UUID, Accumulator> e : byProduct.entrySet()) {
            UUID productId = e.getKey();
            Accumulator acc = e.getValue();
            Product product = productId != null ? products.get(productId) : null;
            String sku = product != null && product.getSku() != null ? product.getSku() : acc.snapshotSku;
            UUID categoryId = product != null && product.getCategory() != null ? product.getCategory().getId() : null;
            rows.add(new ProductSalesRow(productId, sku, titles.get(productId), categoryId,
                    acc.units, acc.orders, acc.revenue));
            totalUnits += acc.units;
            totalRevenue = totalRevenue.add(acc.revenue);
        }
        rows.sort(BEST_SELLERS_FIRST);

        return new ProductSalesReportResponse(from, to, REPORT_CURRENCY,
                totalOrders, totalUnits, totalRevenue, rows);
    }

    /** Most units first, then most revenue; then SKU and id so equal rows keep a stable order. */
    static final Comparator<ProductSalesRow> BEST_SELLERS_FIRST = Comparator
            .comparingLong(ProductSalesRow::unitsSold).reversed()
            .thenComparing(ProductSalesRow::revenue, Comparator.reverseOrder())
            .thenComparing(ProductSalesRow::sku, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(r -> r.productId() == null ? "" : r.productId().toString());

    /** The revenue report's conversion: live rate to AED, the raw amount when there is no rate. */
    private BigDecimal toReportCurrency(BigDecimal amount, String currency) {
        if (amount == null) return BigDecimal.ZERO;
        if (currency == null || currency.isBlank() || REPORT_CURRENCY.equalsIgnoreCase(currency)) return amount;
        try {
            return currencyExchangeService.convert(amount, currency, REPORT_CURRENCY);
        } catch (Exception e) {
            return amount;
        }
    }

    private static UUID asUuid(Object raw) {
        if (raw == null) return null;
        if (raw instanceof UUID id) return id;
        return UUID.fromString(raw.toString());
    }

    private static long asLong(Object raw) {
        return raw instanceof Number n ? n.longValue() : 0L;
    }

    private static BigDecimal asDecimal(Object raw) {
        if (raw == null) return BigDecimal.ZERO;
        if (raw instanceof BigDecimal d) return d;
        if (raw instanceof Number n) return new BigDecimal(n.toString());
        return new BigDecimal(raw.toString());
    }

    private static final class Accumulator {
        String snapshotSku;
        long units;
        long orders;
        BigDecimal revenue = BigDecimal.ZERO;
    }
}
