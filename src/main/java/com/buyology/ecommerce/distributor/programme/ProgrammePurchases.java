package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItem;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItemRepository;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Purchases that count towards targets, rebates, the marketing fund and the annual commitment (the dashboard's
 * {@code programme/purchases.ts}): orders placed or later and not cancelled (one still awaiting its payment does
 * not count yet), by order date in Dubai, valued before VAT and delivery. Per ERPNext item group the value comes
 * from the order's units, a package's price spread over its items; an item no longer in the catalog mirror counts
 * as "Other".
 */
@Component
public class ProgrammePurchases {

    public static final Set<DistributorOrderStatus> COUNTED = EnumSet.of(DistributorOrderStatus.PLACED,
            DistributorOrderStatus.PROCESSING, DistributorOrderStatus.SHIPPED, DistributorOrderStatus.DELIVERED);
    public static final String OTHER = "Other";

    public record Totals(BigDecimal total, Map<String, BigDecimal> categories, int orderCount) {
        public static Totals zero() {
            return new Totals(Money.ZERO, new LinkedHashMap<>(), 0);
        }
    }

    private final ProgrammeOrderQueries orders;
    private final DistributorCatalogItemRepository catalog;

    public ProgrammePurchases(ProgrammeOrderQueries orders, DistributorCatalogItemRepository catalog) {
        this.orders = orders;
        this.catalog = catalog;
    }

    /** Purchases with an order date (Dubai) from {@code from} to {@code to}, both inclusive. */
    @Transactional(readOnly = true)
    public Totals between(UUID companyId, LocalDate from, LocalDate to) {
        if (to.isBefore(from)) return Totals.zero();
        var start = ProgrammeCalendar.startOf(from);
        var end = ProgrammeCalendar.startOf(to.plusDays(1));
        int count = 0;
        BigDecimal total = Money.ZERO;
        for (Object[] row : orders.totals(companyId, COUNTED, start, end)) {
            count = row[0] == null ? 0 : ((Number) row[0]).intValue();
            total = Money.of(row[1] == null ? BigDecimal.ZERO : new BigDecimal(row[1].toString()));
        }
        Map<String, BigDecimal> byItem = new HashMap<>();
        for (Object[] row : orders.unitValues(companyId, COUNTED, start, end)) {
            if (row[0] == null || row[1] == null) continue;
            byItem.merge((String) row[0], new BigDecimal(row[1].toString()), BigDecimal::add);
        }
        Map<String, String> groups = new HashMap<>();
        if (!byItem.isEmpty()) {
            for (DistributorCatalogItem item : catalog.findByItemCodeIn(byItem.keySet())) {
                groups.put(item.getItemCode(), item.getItemGroup());
            }
        }
        return new Totals(total, byGroup(byItem, groups), count);
    }

    /** Values per item code folded into item groups, largest first, rounded to cents. */
    static Map<String, BigDecimal> byGroup(Map<String, BigDecimal> byItem, Map<String, String> groupOf) {
        Map<String, BigDecimal> sums = new HashMap<>();
        byItem.forEach((code, value) -> {
            String group = groupOf.get(code);
            sums.merge(group == null || group.isBlank() ? OTHER : group.trim(), value, BigDecimal::add);
        });
        List<Map.Entry<String, BigDecimal>> entries = new ArrayList<>(sums.entrySet());
        entries.sort((a, b) -> {
            int byValue = b.getValue().compareTo(a.getValue());
            return byValue != 0 ? byValue : a.getKey().compareToIgnoreCase(b.getKey());
        });
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        entries.forEach(e -> out.put(e.getKey(), Money.of(e.getValue())));
        return out;
    }

    /** The calendar year's purchases so far (marketing fund, annual commitment). */
    @Transactional(readOnly = true)
    public Totals yearToDate(UUID companyId, int year, LocalDate today) {
        LocalDate start = LocalDate.of(year, 1, 1);
        LocalDate end = LocalDate.of(year, 12, 31);
        if (today.isBefore(start)) return Totals.zero();
        return between(companyId, start, today.isBefore(end) ? today : end);
    }
}
