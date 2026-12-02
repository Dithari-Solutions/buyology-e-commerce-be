package com.buyology.ecommerce.distributor.sellout;

import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.programme.SkuDirectory.SkuFacts;
import com.buyology.ecommerce.distributor.reseller.ResellerFigures;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.CategoryPoint;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.LineView;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.MonthPoint;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.SkuPoint;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.TotalsView;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Sell-out figures from report lines (the dashboard's {@code sell-out/analytics.ts}). Values are at each reseller's
 * current price level, and at the distributor's list price for sales to other customers. Pure functions.
 */
public final class SellOutFigures {

    private SellOutFigures() {
    }

    /** Facts a line value needs: SKU facts (by lower-case SKU) and each reseller's discount in percent. */
    public record Pricing(Map<String, SkuFacts> skus, Map<UUID, BigDecimal> discountOf) {

        BigDecimal value(LineView line) {
            SkuFacts facts = line.sku() == null ? null : skus.get(line.sku().toLowerCase(Locale.ROOT));
            BigDecimal list = facts == null ? Money.ZERO : facts.listPrice();
            BigDecimal discount = line.resellerId() == null ? null : discountOf.get(line.resellerId());
            return ResellerFigures.lineValue(line.unitsSold(), list, discount == null ? BigDecimal.ZERO : discount);
        }
    }

    /** A month's lines. */
    public record Period(YearMonth period, List<LineView> lines) {}

    /** sold ÷ (sold + on hand), 0–1; null when both are 0. */
    public static Double sellThrough(long sold, long onHand) {
        return sold + onHand > 0 ? (double) sold / (sold + onHand) : null;
    }

    /** Weeks the month-end stock lasts at the month's average weekly sales; null without sales. */
    public static Double weeksOfStock(long sold, long onHand, YearMonth period) {
        if (sold <= 0) return null;
        double weeklySales = sold / (period.lengthOfMonth() / 7.0);
        return onHand / weeklySales;
    }

    public static TotalsView totals(List<LineView> lines, YearMonth period, Pricing pricing) {
        long sold = 0;
        long onHand = 0;
        BigDecimal value = BigDecimal.ZERO;
        for (LineView line : lines) {
            sold += line.unitsSold();
            onHand += line.unitsOnHand();
            value = value.add(pricing.value(line));
        }
        return new TotalsView(lines.size(), sold, onHand, Money.of(value), sellThrough(sold, onHand), weeksOfStock(sold, onHand, period));
    }

    /** One point per reported month, oldest first. */
    public static List<MonthPoint> months(List<Period> reported, Pricing pricing) {
        List<Period> sorted = new ArrayList<>(reported);
        sorted.sort(Comparator.comparing(Period::period));
        List<MonthPoint> out = new ArrayList<>();
        for (Period p : sorted) {
            TotalsView t = totals(p.lines(), p.period(), pricing);
            out.add(new MonthPoint(p.period().toString(), t.unitsSold(), t.unitsOnHand(), t.value(), t.sellThrough()));
        }
        return out;
    }

    /** Units and value per ERPNext item group (largest first); SKUs no longer in the catalog are left out. */
    public static List<CategoryPoint> categories(List<Period> reported, Pricing pricing) {
        Map<String, long[]> units = new LinkedHashMap<>();
        Map<String, BigDecimal> values = new HashMap<>();
        for (Period p : reported) {
            for (LineView line : p.lines()) {
                SkuFacts facts = pricing.skus().get(line.sku().toLowerCase(Locale.ROOT));
                if (facts == null) continue;
                String category = facts.category() == null ? "Other" : facts.category();
                units.computeIfAbsent(category, k -> new long[1])[0] += line.unitsSold();
                values.merge(category, pricing.value(line), BigDecimal::add);
            }
        }
        List<CategoryPoint> out = new ArrayList<>();
        units.forEach((category, u) -> out.add(new CategoryPoint(category, u[0], Money.of(values.get(category)))));
        out.sort(Comparator.comparingLong(CategoryPoint::units).reversed().thenComparing(CategoryPoint::category));
        return out;
    }

    /** The best-selling SKUs (by units, then SKU), with stock on hand at the end of the latest reported month. */
    public static List<SkuPoint> topSkus(List<Period> reported, Pricing pricing, int limit) {
        Period latest = reported.stream().max(Comparator.comparing(Period::period)).orElse(null);
        Map<String, Long> onHand = new HashMap<>();
        if (latest != null) {
            for (LineView line : latest.lines()) onHand.merge(line.sku().toLowerCase(Locale.ROOT), (long) line.unitsOnHand(), Long::sum);
        }
        Map<String, SkuFacts> factsBySku = new LinkedHashMap<>();
        Map<String, long[]> units = new HashMap<>();
        Map<String, BigDecimal> values = new HashMap<>();
        for (Period p : reported) {
            for (LineView line : p.lines()) {
                String key = line.sku().toLowerCase(Locale.ROOT);
                SkuFacts facts = pricing.skus().get(key);
                if (facts == null) continue;
                factsBySku.putIfAbsent(key, facts);
                units.computeIfAbsent(key, k -> new long[1])[0] += line.unitsSold();
                values.merge(key, pricing.value(line), BigDecimal::add);
            }
        }
        List<SkuPoint> out = new ArrayList<>();
        factsBySku.forEach((key, facts) -> {
            long u = units.get(key)[0];
            if (u > 0) {
                out.add(new SkuPoint(facts.sku(), facts.name(), facts.category(), u, Money.of(values.get(key)),
                        onHand.getOrDefault(key, 0L)));
            }
        });
        out.sort(Comparator.comparingLong(SkuPoint::units).reversed().thenComparing(SkuPoint::sku));
        return out.size() > limit ? out.subList(0, limit) : out;
    }
}
