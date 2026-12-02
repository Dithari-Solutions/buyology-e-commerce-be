package com.buyology.ecommerce.distributor.reseller;

import com.buyology.ecommerce.distributor.programme.SkuDirectory.SkuFacts;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.MonthView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.TopProductView;
import com.buyology.ecommerce.distributor.sellout.SellOutData.PeriodLines;
import com.buyology.ecommerce.distributor.sellout.SellOutReportLine;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** What a reseller bought, from the sell-out lines that name it, at its level's discount (sell-out/analytics.ts). */
class ResellerFiguresTest {

    private static final UUID SHOP = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();
    private static final Map<String, SkuFacts> SKUS = Map.of(
            "dth-lap", new SkuFacts("DTH-LAP", "Laptop", "Laptops", new BigDecimal("333.33")),
            "dth-phn", new SkuFacts("DTH-PHN", "Phone", "Phones", new BigDecimal("100.00")));

    private static SellOutReportLine line(String sku, int sold, UUID reseller) {
        return new SellOutReportLine(UUID.randomUUID(), 0, sku, sold, 0, reseller);
    }

    private static PeriodLines period(String month, SellOutReportLine... lines) {
        return new PeriodLines(YearMonth.parse(month), List.of(lines));
    }

    @Test
    void theUnitPriceIsRoundedBeforeItIsMultiplied() {
        // 333.33 × 0.9 = 299.997 → 300.00 a unit, as resellerUnitPrice rounds it.
        assertThat(ResellerFigures.unitPrice(new BigDecimal("333.33"), new BigDecimal("10"))).isEqualByComparingTo("300.00");
        assertThat(ResellerFigures.lineValue(3, new BigDecimal("333.33"), new BigDecimal("10"))).isEqualByComparingTo("900.00");
    }

    @Test
    void yearTotalsCountOnlyThatYearButTheLastPurchaseLooksAtEveryMonth() {
        List<PeriodLines> reported = List.of(
                period("2025-12", line("DTH-LAP", 4, SHOP)),
                period("2026-01", line("DTH-LAP", 2, SHOP), line("DTH-PHN", 5, OTHER)),
                period("2026-02", line("DTH-PHN", 0, SHOP)));
        Map<UUID, ResellerFigures.Totals> totals = ResellerFigures.totals(reported, 2026, SKUS,
                Map.of(SHOP, new BigDecimal("10"), OTHER, BigDecimal.ZERO));
        assertThat(totals.get(SHOP).units()).isEqualTo(2);
        assertThat(totals.get(SHOP).value()).isEqualByComparingTo("600.00");
        // A zero-unit line is not a purchase.
        assertThat(totals.get(SHOP).lastPurchase()).isEqualTo(YearMonth.of(2026, 1));
        assertThat(totals.get(OTHER).value()).isEqualByComparingTo("500.00");
    }

    @Test
    void monthsAreAContinuousRunEndingWithTheLatestReport() {
        List<PeriodLines> reported = List.of(
                period("2026-01", line("DTH-PHN", 1, SHOP)),
                period("2026-04", line("DTH-PHN", 2, SHOP)));
        List<MonthView> months = ResellerFigures.months(reported, SHOP, SKUS, BigDecimal.ZERO);
        assertThat(months).extracting(MonthView::period).containsExactly("2026-01", "2026-02", "2026-03", "2026-04");
        assertThat(months).extracting(MonthView::units).containsExactly(1L, 0L, 0L, 2L);
    }

    @Test
    void atMostTwelveMonthsAreShown() {
        PeriodLines first = period("2024-01", line("DTH-PHN", 1, SHOP));
        PeriodLines last = period("2026-06", line("DTH-PHN", 1, SHOP));
        List<MonthView> months = ResellerFigures.months(List.of(first, last), SHOP, SKUS, BigDecimal.ZERO);
        assertThat(months).hasSize(12);
        assertThat(months.get(0).period()).isEqualTo("2025-07");
    }

    @Test
    void topProductsAreByUnitsThenSkuAndSkipUnknownSkus() {
        List<PeriodLines> reported = List.of(period("2026-03",
                line("DTH-PHN", 3, SHOP), line("DTH-LAP", 3, SHOP), line("GONE-1", 50, SHOP), line("DTH-PHN", 9, OTHER)));
        List<TopProductView> top = ResellerFigures.topProducts(reported, SHOP, SKUS, BigDecimal.ZERO);
        assertThat(top).extracting(TopProductView::sku).containsExactly("DTH-LAP", "DTH-PHN");
    }
}
