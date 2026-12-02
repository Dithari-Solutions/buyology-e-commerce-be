package com.buyology.ecommerce.distributor.sellout;

import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
import com.buyology.ecommerce.distributor.programme.SkuDirectory.SkuFacts;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** JSON shapes of the sell-out endpoints, after the dashboard's {@code sell-out/types.ts}. */
public final class SellOutDtos {

    private SellOutDtos() {
    }

    /** A line as the editor holds it: raw text, so mistakes can be shown and fixed. Also the stored draft form. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DraftLine(String sku, String unitsSold, String unitsOnHand, String resellerId, String resellerInput) {}

    /** A submitted line (the TS {@code SellOutLine}). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LineView(String sku, int unitsSold, int unitsOnHand, UUID resellerId) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LineProblem(int index, String field, String code, String value) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EventView(String kind, Instant at, String by, String comment) {}

    public record TotalsView(int lines, long unitsSold, long unitsOnHand, BigDecimal value, Double sellThrough,
                             Double weeksOfStock) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ReportView(String period, String status, List<LineView> lines, List<DraftLine> draft, Instant createdAt,
                             Instant updatedAt, String updatedBy, Instant firstSubmittedAt, Instant submittedAt,
                             String submittedBy, Instant decidedAt, String correctionComment, StoredFileView upload,
                             List<EventView> history, String dueDate, Instant dueAt, Instant correctionDueAt,
                             boolean overdue, boolean late, boolean periodEnded, boolean editable, boolean isCurrent,
                             TotalsView totals) {}

    public record MonthPoint(String period, long unitsSold, long unitsOnHand, BigDecimal value, Double sellThrough) {}

    public record CategoryPoint(String category, long units, BigDecimal value) {}

    public record SkuPoint(String sku, String name, String category, long units, BigDecimal value, long onHand) {}

    public record OverviewView(ReportView current, List<ReportView> reports, List<ReportView> needsAction,
                               ReportView latestReported, List<MonthPoint> months, List<CategoryPoint> categories,
                               List<SkuPoint> topSkus) {}

    public record EditorReseller(UUID id, String company, String status, String priceLevel) {}

    public record EditorData(List<SkuFacts> skus, List<EditorReseller> resellers) {}

    public record CsvImportView(List<DraftLine> lines, List<Integer> rowNumbers, List<LineProblem> problems,
                                StoredFileView upload) {}

    public record AdminReportView(@JsonUnwrapped ReportView report, CompanyRef company, Map<UUID, String> resellers) {}

    // ── inputs ───────────────────────────────────────────────────────────────────

    public record ReportInput(List<DraftLine> lines, UUID uploadId) {}

    public record CommentInput(String comment) {}

    // ── network summary ──────────────────────────────────────────────────────────

    public record CurrentSummary(String period, String status, String dueDate, boolean overdue, String href) {}

    public record LastMonthSummary(String period, String status, long unitsSold, long unitsOnHand, Double sellThrough,
                                   Double weeksOfStock) {}

    public record SellOutSummary(CurrentSummary current, long needsAction, LastMonthSummary lastMonth) {}
}
