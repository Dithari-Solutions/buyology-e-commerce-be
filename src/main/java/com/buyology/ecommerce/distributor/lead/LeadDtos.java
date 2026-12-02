package com.buyology.ecommerce.distributor.lead;

import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** JSON shapes of the lead endpoints, after the dashboard's {@code leads/types.ts}. */
public final class LeadDtos {

    private LeadDtos() {
    }

    public record InterestView(List<String> categories, int units, String frequency) {}

    public record NoteView(UUID id, Instant at, String authorName, String text) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EventView(UUID id, String kind, Instant at, String by, String reason, String detail, Boolean late) {}

    public record ResellerRef(UUID id, String company, String status) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LeadView(String id, UUID uuid, String kind, String source, String company, String contactName, String email,
                           String phone, String city, String country, InterestView interest, String message,
                           Instant assignedAt, Instant respondBy, String status, Instant respondedAt, String declineReason,
                           String lostReason, String reasonDetail, UUID resellerId, List<NoteView> notes,
                           List<EventView> history, boolean overdue, boolean dueSoon, ResellerRef reseller) {}

    /**
     * One distributor the lead was given to. The current assignment carries the lead's own deadline and status; an
     * earlier one the deadline it had (assigned + the response hours) and how it ended: declined or reassigned.
     */
    public record AssignmentView(UUID companyId, String companyName, Instant assignedAt, Instant respondBy, String status) {}

    /**
     * The staff view. The assigned distributor is {@code distributor}: {@code company} is already LeadView's own
     * field (the lead's business name), and two {@code company} keys in one object would lose the first.
     */
    public record AdminLeadView(@JsonUnwrapped LeadView lead, CompanyRef distributor, List<AssignmentView> assignments) {}

    // ── inputs ───────────────────────────────────────────────────────────────────

    public record ReasonInput(String reason, String detail) {}

    public record StepInput(String step) {}

    public record ConvertInput(Boolean createReseller, String priceLevel, String accountManagerId) {}

    public record NoteInput(String text) {}

    public record InterestInput(List<String> categories, Integer units, String frequency) {}

    public record LeadInput(UUID companyId, String kind, String source, String company, String contactName, String email,
                            String phone, String city, String country, InterestInput interest, String message) {}

    public record ReassignInput(UUID companyId, String note) {}

    /** The network summary's lead figures. */
    public record LeadCounts(long awaitingResponse, long overdue, long dueSoon, long open) {}
}
