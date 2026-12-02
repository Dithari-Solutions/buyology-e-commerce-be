package com.buyology.ecommerce.distributor.mdf;

import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** JSON shapes of the marketing fund endpoints, after the dashboard's {@code mdf/types.ts}. */
public final class MdfDtos {

    private MdfDtos() {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EventView(String status, Instant at, String by, String note) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ClaimView(Instant submittedAt, String submittedBy, BigDecimal actualAmount, List<StoredFileView> proofs,
                            String results, Instant decidedAt, String rejectionReason, String creditNoteId) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RequestView(String id, UUID uuid, int fundYear, Instant createdAt, String createdBy, Instant updatedAt,
                              String activityType, String title, LocalDate plannedDate, BigDecimal amount, String description,
                              String status, BigDecimal approvedAmount, String decisionComment, Instant decidedAt,
                              ClaimView claim, List<EventView> history) {}

    public record BalanceView(int year, BigDecimal accrualPercent, BigDecimal purchases, BigDecimal accrued, BigDecimal committed,
                              BigDecimal claimed, BigDecimal available, LocalDate expiresOn, long daysToExpiry) {}

    public record OverviewView(BalanceView balance, List<RequestView> requests) {}

    public record DetailView(RequestView request, BalanceView balance, boolean creditNoteOnAccount) {}

    public record AdminRequestView(@JsonUnwrapped RequestView request, CompanyRef company, BalanceView balance) {}

    // ── inputs ───────────────────────────────────────────────────────────────────

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FileRef(UUID id) {}

    public record RequestInput(String activityType, String title, String plannedDate, BigDecimal amount, String description,
                               Boolean submit) {}

    public record ClaimInput(BigDecimal actualAmount, List<FileRef> proofs, String results) {}

    public record DecisionInput(String decision, String comment, BigDecimal approvedAmount) {}

    public record ClaimDecisionInput(String decision, String reason) {}
}
