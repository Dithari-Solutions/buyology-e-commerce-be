package com.buyology.ecommerce.distributor.compliance;

import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** JSON shapes of the compliance document endpoints, after the dashboard's {@code documents/types.ts}. */
public final class ComplianceDtos {

    private ComplianceDtos() {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EventView(String status, Instant at, String by, String note) {}

    public record PreviousView(StoredFileView file, LocalDate expiresOn, Instant approvedAt) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DocumentView(String kind, String status, StoredFileView file, LocalDate expiresOn, Instant uploadedAt,
                               String uploadedBy, Instant reviewedAt, String reason, PreviousView previous,
                               List<EventView> history, String state,
                               @JsonInclude(JsonInclude.Include.ALWAYS) Long daysToExpiry,
                               @JsonInclude(JsonInclude.Include.ALWAYS) String previousState) {}

    public record AdminDocumentView(@JsonUnwrapped DocumentView document, CompanyRef company) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FileRef(UUID id) {}

    public record UploadInput(FileRef file, String expiresOn) {}

    public record ReviewInput(String decision, String reason) {}
}
