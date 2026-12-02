package com.buyology.ecommerce.distributor.target;

import com.buyology.ecommerce.distributor.programme.ProgrammeProperties;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties.RebateTier;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The dashboard's targets/rebates.ts scale: tiers are reached on exact figures, never on the rounded percent. */
class RebateMathTest {

    private static final List<RebateTier> TIERS = new ProgrammeProperties().rebateTierList();
    private static final BigDecimal TARGET = new BigDecimal("100000.00");

    private static BigDecimal d(String value) {
        return new BigDecimal(value);
    }

    @Test
    void theDefaultScaleIsNinetyHundredHundredTwenty() {
        assertThat(TIERS).extracting(t -> t.fromPercent().toPlainString() + ":" + t.ratePercent().toPlainString())
                .containsExactly("90:1", "100:2", "120:3");
    }

    @Test
    void aTierIsReachedExactlyAtItsThreshold() {
        assertThat(RebateMath.tierFor(d("89999.99"), TARGET, TIERS)).isNull();
        assertThat(RebateMath.tierFor(d("90000.00"), TARGET, TIERS).ratePercent()).isEqualByComparingTo("1");
        assertThat(RebateMath.tierFor(d("119999.99"), TARGET, TIERS).ratePercent()).isEqualByComparingTo("2");
        assertThat(RebateMath.tierFor(d("120000"), TARGET, TIERS).ratePercent()).isEqualByComparingTo("3");
        assertThat(RebateMath.tierFor(d("500000"), BigDecimal.ZERO, TIERS)).isNull();
    }

    @Test
    void aPercentShownAsNinetyIsNotNinety() {
        BigDecimal purchases = d("89960.00");
        assertThat(RebateMath.achievementPercent(purchases, TARGET)).isEqualByComparingTo("90.0");
        assertThat(RebateMath.tierFor(purchases, TARGET, TIERS)).isNull();
        assertThat(RebateMath.nextTierFor(purchases, TARGET, TIERS).fromPercent()).isEqualByComparingTo("90");
    }

    @Test
    void theRebateIsTheRateOfTheQuartersPurchases() {
        RebateTier tier = RebateMath.tierFor(d("106100.00"), TARGET, TIERS);
        assertThat(RebateMath.rebateAmount(d("106100.00"), tier)).isEqualByComparingTo("2122.00");
        assertThat(RebateMath.rebateAmount(d("50000"), null)).isEqualByComparingTo("0");
    }

    @Test
    void neededForTheNextTierRoundsUpToTheCent() {
        RebateTier next = RebateMath.nextTierFor(d("100000.004"), new BigDecimal("90000.01"), TIERS);
        assertThat(next.fromPercent()).isEqualByComparingTo("120");
        // 120% of 90,000.01 = 108,000.012 -> 8,000.008 still needed -> 8,000.01.
        assertThat(RebateMath.neededFor(d("100000.004"), new BigDecimal("90000.01"), next)).isEqualByComparingTo("8000.01");
        assertThat(RebateMath.neededFor(d("1"), TARGET, null)).isEqualByComparingTo("0");
    }

    @Test
    void theProjectionScalesTheRunRateToTheWholeQuarter() {
        assertThat(RebateMath.projected(d("30000"), 30, 92)).isEqualByComparingTo("92000.00");
        assertThat(RebateMath.projected(d("30000"), 0, 92)).isEqualByComparingTo("30000.00");
    }
}
