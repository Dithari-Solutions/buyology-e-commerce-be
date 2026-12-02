package com.buyology.ecommerce.distributor.target;

import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.programme.ProgrammeCalendar.Quarter;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties.RebateTier;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** JSON shapes of the target and rebate endpoints, after the dashboard's {@code targets/types.ts}. */
public final class TargetDtos {

    private TargetDtos() {
    }

    public record QuarterView(String id, int year, int number, LocalDate start, LocalDate end, int days) {
        public static QuarterView of(Quarter q) {
            return new QuarterView(q.id(), q.year(), q.number(), q.start(), q.end(), q.days());
        }
    }

    public record TierView(BigDecimal fromPercent, BigDecimal ratePercent) {
        public static TierView of(RebateTier tier) {
            return tier == null ? null : new TierView(tier.fromPercent(), tier.ratePercent());
        }
    }

    public record CategoryProgressView(String category, BigDecimal target, BigDecimal purchases, BigDecimal achievementPercent) {}

    public record CurrentQuarterView(QuarterView quarter, BigDecimal target, BigDecimal purchases, int orderCount,
                                     BigDecimal achievementPercent, TierView tier, BigDecimal earnedSoFar, TierView nextTier,
                                     BigDecimal neededForNextTier, int daysElapsed, int daysLeft, BigDecimal projectedPurchases,
                                     BigDecimal projectedPercent, TierView projectedTier, BigDecimal projectedRebate,
                                     List<CategoryProgressView> categories) {}

    public record RebatePayoutView(String quarter, BigDecimal purchases, BigDecimal achievementPercent, BigDecimal ratePercent,
                                   BigDecimal amount, String creditNoteId, Instant paidAt) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PastQuarterView(QuarterView quarter, BigDecimal target, BigDecimal purchases, BigDecimal achievementPercent,
                                  BigDecimal ratePercent, BigDecimal rebate, String status, RebatePayoutView payout,
                                  boolean payoutOnAccount) {}

    public record TargetsOverview(CurrentQuarterView current, QuarterView currentQuarter, List<PastQuarterView> past,
                                  List<TierView> tiers) {}

    public record ClosingView(BigDecimal total, Map<String, BigDecimal> categories) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record QuarterTargetView(String quarter, BigDecimal total, Map<String, BigDecimal> categories,
                                    ClosingView closingPurchases, Instant updatedAt, String updatedBy) {}

    public record AdminTargets(CompanyRef company, List<QuarterTargetView> targets, TargetsOverview overview,
                               List<String> itemGroups) {}

    public record AdminRebateView(@JsonUnwrapped PastQuarterView quarter, CompanyRef company) {}

    // ── inputs ───────────────────────────────────────────────────────────────────

    public record ClosingInput(BigDecimal total, Map<String, BigDecimal> categories) {}

    public record TargetInput(BigDecimal total, Map<String, BigDecimal> categories, ClosingInput closingPurchases) {}
}
