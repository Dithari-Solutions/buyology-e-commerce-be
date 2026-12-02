package com.buyology.ecommerce.distributor.support;

import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.order.OrderDtos.PersonRef;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** JSON shapes of the support endpoints, after the dashboard's {@code support/types.ts}. */
public final class SupportDtos {

    private SupportDtos() {
    }

    public record LinkView(String kind, String id) {}

    public record MessageView(UUID id, Instant at, String from, String authorName, String body, List<StoredFileView> attachments) {}

    public record EventView(String status, Instant at, String by) {}

    public record ResponseView(int hours, Instant dueAt, boolean overdue, Double firstResponseHours) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TicketView(String id, UUID uuid, Instant createdAt, Instant updatedAt, PersonRef createdBy, String category,
                             String priority, String subject, LinkView link, String status, List<MessageView> messages,
                             List<EventView> history, Instant resolvedAt, Instant closedAt, ResponseView response,
                             @JsonInclude(JsonInclude.Include.ALWAYS) Instant reopenUntil) {}

    public record AssigneeView(UUID userId, String name) {}

    public record AdminTicketView(@JsonUnwrapped TicketView ticket, CompanyRef company, AssigneeView assignee) {}

    // ── inputs ───────────────────────────────────────────────────────────────────

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FileRef(UUID id) {}

    public record LinkInput(String kind, String id) {}

    public record NewTicketInput(String category, String priority, String subject, String body, LinkInput link,
                                 List<FileRef> attachments) {}

    public record MessageInput(String body, List<FileRef> attachments) {}

    public record ResolveInput(String body) {}

    public record AssignInput(UUID assigneeUserId) {}

    /** The programme summary's support figures. */
    public record SupportCounts(long waitingOnYou, long open, long overdue) {}
}
