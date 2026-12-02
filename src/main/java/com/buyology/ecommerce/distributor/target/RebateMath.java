package com.buyology.ecommerce.distributor.target;

import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties.RebateTier;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * The rebate scale (the dashboard's {@code targets/rebates.ts}). Whether purchases reach a tier is compared exactly
 * (purchases × 100 ≥ fromPercent × target), never on the rounded percent, so 89.96% shown as "90.0%" does not pay.
 */
public final class RebateMath {

    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private RebateMath() {
    }

    /** Achievement of a target in percent, one decimal, for display. 0 without a target. */
    public static BigDecimal achievementPercent(BigDecimal purchases, BigDecimal target) {
        if (target == null || target.signum() <= 0) return BigDecimal.ZERO.setScale(1);
        return purchases.multiply(HUNDRED).divide(target, 1, RoundingMode.HALF_UP);
    }

    static boolean reaches(BigDecimal purchases, BigDecimal target, RebateTier tier) {
        return target != null && target.signum() > 0
                && purchases.multiply(HUNDRED).compareTo(tier.fromPercent().multiply(target)) >= 0;
    }

    /** The highest tier reached, or null below the first. */
    public static RebateTier tierFor(BigDecimal purchases, BigDecimal target, List<RebateTier> tiers) {
        RebateTier reached = null;
        for (RebateTier tier : tiers) {
            if (reaches(purchases, target, tier)) reached = tier;
        }
        return reached;
    }

    public static RebateTier nextTierFor(BigDecimal purchases, BigDecimal target, List<RebateTier> tiers) {
        for (RebateTier tier : tiers) {
            if (!reaches(purchases, target, tier)) return tier;
        }
        return null;
    }

    public static BigDecimal rebateAmount(BigDecimal purchases, RebateTier tier) {
        return tier == null ? Money.ZERO : Money.percentOf(purchases, tier.ratePercent());
    }

    /** Purchases still needed to reach a tier, rounded up to the cent; 0 when reached or without a tier. */
    public static BigDecimal neededFor(BigDecimal purchases, BigDecimal target, RebateTier tier) {
        if (tier == null || target == null) return Money.ZERO;
        BigDecimal needed = tier.fromPercent().multiply(target).divide(HUNDRED, 6, RoundingMode.HALF_UP).subtract(purchases);
        return needed.signum() > 0 ? needed.setScale(2, RoundingMode.CEILING) : Money.ZERO;
    }

    /** At the run rate so far, the quarter's purchases at its end. */
    public static BigDecimal projected(BigDecimal purchases, int daysElapsed, int days) {
        if (daysElapsed <= 0) return Money.of(purchases);
        return purchases.multiply(BigDecimal.valueOf(days)).divide(BigDecimal.valueOf(daysElapsed), 2, RoundingMode.HALF_UP);
    }
}
