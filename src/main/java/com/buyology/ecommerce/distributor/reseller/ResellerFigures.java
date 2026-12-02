package com.buyology.ecommerce.distributor.reseller;

import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.programme.SkuDirectory.SkuFacts;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.MonthView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.TopProductView;
import com.buyology.ecommerce.distributor.sellout.SellOutData.PeriodLines;
import com.buyology.ecommerce.distributor.sellout.SellOutReportLine;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * What resellers bought, from the sell-out lines that name them (the dashboard's {@code sell-out/analytics.ts}
 * resellerPurchases): units, and value at the reseller's current price level, i.e. units × round(list price ×
 * (1 − discount)). Pure functions over already-loaded data, so they are tested without a database.
 */
public final class ResellerFigures {

    /** Months shown in a reseller's purchase chart, at most. */
    static final int CHART_MONTHS = 12;
    static final int TOP_PRODUCTS = 5;
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private ResellerFigures() {
    }

    /** Year totals and the last month with purchases, per reseller. */
    public record Totals(long units, BigDecimal value, YearMonth lastPurchase) {
        static Totals empty() { return new Totals(0, Money.ZERO, null); }
    }

    /** The price one unit costs a reseller at a discount (percent) off the list price. */
    public static BigDecimal unitPrice(BigDecimal listPrice, BigDecimal discountPercent) {
        if (listPrice == null) return Money.ZERO;
        BigDecimal factor = BigDecimal.ONE.subtract(discountPercent.divide(HUNDRED, 6, RoundingMode.HALF_UP));
        return Money.of(listPrice.multiply(factor));
    }

    public static BigDecimal lineValue(int units, BigDecimal listPrice, BigDecimal discountPercent) {
        return Money.of(unitPrice(listPrice, discountPercent).multiply(BigDecimal.valueOf(units)));
    }

    /** Per reseller: units and value bought in {@code year}, and the latest month (any year) with units. */
    public static Map<UUID, Totals> totals(List<PeriodLines> reported, int year, Map<String, SkuFacts> skus,
                                           Map<UUID, BigDecimal> discountOf) {
        Map<UUID, long[]> units = new HashMap<>();
        Map<UUID, BigDecimal> values = new HashMap<>();
        Map<UUID, YearMonth> last = new HashMap<>();
        for (PeriodLines period : reported) {
            for (SellOutReportLine line : period.lines()) {
                UUID reseller = line.getResellerId();
                if (reseller == null || line.getUnitsSold() <= 0) continue;
                last.merge(reseller, period.period(), (a, b) -> a.isAfter(b) ? a : b);
                if (period.period().getYear() != year) continue;
                units.computeIfAbsent(reseller, k -> new long[1])[0] += line.getUnitsSold();
                BigDecimal discount = discountOf.getOrDefault(reseller, BigDecimal.ZERO);
                values.merge(reseller, lineValue(line.getUnitsSold(), priceOf(skus, line.getSku()), discount), BigDecimal::add);
            }
        }
        Map<UUID, Totals> out = new HashMap<>();
        for (UUID reseller : last.keySet()) {
            long[] u = units.get(reseller);
            out.put(reseller, new Totals(u == null ? 0 : u[0], Money.of(values.getOrDefault(reseller, BigDecimal.ZERO)),
                    last.get(reseller)));
        }
        return out;
    }

    /**
     * A continuous run of reported months (months without purchases as 0), from the first report, at most a year
     * back, to the latest one.
     */
    public static List<MonthView> months(List<PeriodLines> reported, UUID resellerId, Map<String, SkuFacts> skus,
                                         BigDecimal discount) {
        List<MonthView> out = new ArrayList<>();
        if (reported.isEmpty()) return out;
        YearMonth first = reported.get(0).period();
        YearMonth latest = reported.get(reported.size() - 1).period();
        long span = Math.min(ChronoUnit.MONTHS.between(first, latest), CHART_MONTHS - 1);
        Map<YearMonth, PeriodLines> byPeriod = new HashMap<>();
        reported.forEach(p -> byPeriod.put(p.period(), p));
        for (long i = span; i >= 0; i--) {
            YearMonth month = latest.minusMonths(i);
            long units = 0;
            BigDecimal value = Money.ZERO;
            PeriodLines lines = byPeriod.get(month);
            if (lines != null) {
                for (SellOutReportLine line : lines.lines()) {
                    if (!resellerId.equals(line.getResellerId())) continue;
                    units += line.getUnitsSold();
                    value = value.add(lineValue(line.getUnitsSold(), priceOf(skus, line.getSku()), discount));
                }
            }
            out.add(new MonthView(month.toString(), units, Money.of(value)));
        }
        return out;
    }

    /** The reseller's top products over the chart window, by units (then SKU), at most five. */
    public static List<TopProductView> topProducts(List<PeriodLines> reported, UUID resellerId, Map<String, SkuFacts> skus,
                                                   BigDecimal discount) {
        if (reported.isEmpty()) return List.of();
        YearMonth latest = reported.get(reported.size() - 1).period();
        YearMonth from = latest.minusMonths(CHART_MONTHS - 1);
        Map<String, long[]> units = new LinkedHashMap<>();
        Map<String, BigDecimal> values = new HashMap<>();
        Map<String, String> names = new HashMap<>();
        for (PeriodLines period : reported) {
            if (period.period().isBefore(from)) continue;
            for (SellOutReportLine line : period.lines()) {
                if (!resellerId.equals(line.getResellerId())) continue;
                SkuFacts facts = skus.get(line.getSku().toLowerCase(Locale.ROOT));
                if (facts == null) continue;
                units.computeIfAbsent(facts.sku(), k -> new long[1])[0] += line.getUnitsSold();
                values.merge(facts.sku(), lineValue(line.getUnitsSold(), facts.listPrice(), discount), BigDecimal::add);
                names.put(facts.sku(), facts.name());
            }
        }
        List<TopProductView> out = new ArrayList<>();
        units.forEach((sku, u) -> {
            if (u[0] > 0) out.add(new TopProductView(sku, names.get(sku), u[0], Money.of(values.get(sku))));
        });
        out.sort(Comparator.comparingLong(TopProductView::units).reversed().thenComparing(TopProductView::sku));
        return out.size() > TOP_PRODUCTS ? out.subList(0, TOP_PRODUCTS) : out;
    }

    private static BigDecimal priceOf(Map<String, SkuFacts> skus, String sku) {
        SkuFacts facts = sku == null ? null : skus.get(sku.toLowerCase(Locale.ROOT));
        return facts == null ? Money.ZERO : facts.listPrice();
    }
}
