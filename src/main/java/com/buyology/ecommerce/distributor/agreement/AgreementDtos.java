package com.buyology.ecommerce.distributor.agreement;

import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** JSON shapes of the agreement endpoints, after the dashboard's {@code agreement/types.ts}. */
public final class AgreementDtos {

    private AgreementDtos() {
    }

    /** Also the stored form of a contact (contacts_json). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ContactView(String role, String name, String email, String phone) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AmendmentView(String id, LocalDate effectiveDate, String title, String summary, StoredFileView file) {}

    public record RequestView(String ticketId, String kind, Instant at, String by) {}

    public record AgreementView(String number, Instant signedAt, StoredFileView signedFile, List<String> territory,
                                Map<String, String> exclusivity, List<String> brands, List<String> categories,
                                LocalDate startDate, LocalDate endDate, int renewalTermMonths, int noticeDays,
                                BigDecimal annualCommitment, String paymentTermsNote, List<ContactView> contacts,
                                List<AmendmentView> amendments, List<RequestView> requests) {}

    public record PaymentTermsView(int termDays, BigDecimal creditLimit) {}

    public record RenewalView(LocalDate renewsOn, LocalDate noticeDeadline, long daysToNotice, long daysToEnd) {}

    public record CommitmentView(int year, BigDecimal amount, BigDecimal purchases, BigDecimal percent, BigDecimal remaining,
                                 LocalDate yearEnd, long daysLeft) {}

    public record FullView(AgreementView agreement, PaymentTermsView paymentTerms, RenewalView renewal, CommitmentView commitment) {}

    public record AdminAgreementView(CompanyRef company, AgreementView agreement, FullView view) {}

    // ── inputs ───────────────────────────────────────────────────────────────────

    public record ChangeRequestInput(String kind, String subject, String message) {}

    public record AgreementInput(String number, String signedAt, List<String> territory, Map<String, String> exclusivity,
                                 List<String> brands, List<String> categories, String startDate, String endDate,
                                 Integer renewalTermMonths, Integer noticeDays, BigDecimal annualCommitment,
                                 String paymentTermsNote, List<ContactView> contacts) {}

    public record AmendmentInput(String effectiveDate, String title, String summary) {}
}
