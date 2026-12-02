package com.buyology.ecommerce.distributor.sellout;

import com.buyology.ecommerce.distributor.programme.SkuDirectory.SkuFacts;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.CategoryPoint;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.LineView;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.SkuPoint;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.TotalsView;
import com.buyology.ecommerce.distributor.sellout.SellOutFigures.Period;
import com.buyology.ecommerce.distributor.sellout.SellOutFigures.Pricing;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/** The figures the sell-out pages chart (sell-out/analytics.ts). */
class SellOutFiguresTest {

    private static final UUID SHOP = UUID.randomUUID();
    private static final Pricing PRICING = new Pricing(Map.of(
            "a", new SkuFacts("A", "Laptop A", "Laptops", new BigDecimal("1000.00")),
            "b", new SkuFacts("B", "Phone B", "Phones", new BigDecimal("200.00"))),
            Map.of(SHOP, new BigDecimal("10")));

    @Test
    void totalsValueResellerLinesAtTheirLevelAndOthersAtList() {
        TotalsView totals = SellOutFigures.totals(List.of(new LineView("A", 2, 10, SHOP), new LineView("B", 5, 0, null)),
                YearMonth.of(2026, 2), PRICING);
        assertThat(totals.lines()).isEqualTo(2);
        assertThat(totals.unitsSold()).isEqualTo(7);
        assertThat(totals.unitsOnHand()).isEqualTo(10);
        assertThat(totals.value()).isEqualByComparingTo("2800.00"); // 2 × 900 + 5 × 200
        assertThat(totals.sellThrough()).isCloseTo(7 / 17.0, within(1e-9));
        // February 2026 has 28 days: 7 sold in 4 weeks = 1.75 a week; 10 on hand last 5.714… weeks.
        assertThat(totals.weeksOfStock()).isCloseTo(10 / 1.75, within(1e-9));
    }

    @Test
    void noMovementHasNoRatios() {
        TotalsView none = SellOutFigures.totals(List.of(new LineView("A", 0, 0, null)), YearMonth.of(2026, 3), PRICING);
        assertThat(none.sellThrough()).isNull();
        assertThat(none.weeksOfStock()).isNull();
    }

    @Test
    void categoriesAndTopSkusUseTheCatalogAndTheLatestStock() {
        List<Period> reported = List.of(
                new Period(YearMonth.of(2026, 1), List.of(new LineView("A", 1, 4, null), new LineView("B", 6, 9, null))),
                new Period(YearMonth.of(2026, 2), List.of(new LineView("A", 2, 7, null), new LineView("ZZ", 99, 1, null))));
        List<CategoryPoint> categories = SellOutFigures.categories(reported, PRICING);
        assertThat(categories).extracting(CategoryPoint::category).containsExactly("Phones", "Laptops");
        List<SkuPoint> top = SellOutFigures.topSkus(reported, PRICING, 8);
        assertThat(top).extracting(SkuPoint::sku).containsExactly("B", "A");
        assertThat(top.get(1).onHand()).isEqualTo(7); // from February, the latest month
        assertThat(top.get(0).onHand()).isZero();     // B is not in February's lines
    }
}
