package com.buyology.ecommerce.distributor.payment;

import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.order.OrderDtos.PersonRef;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** JSON shapes of the payment endpoints, after the dashboard's bank-transfer and payment types. */
public final class PaymentDtos {

    private PaymentDtos() {
    }

    // ── files ────────────────────────────────────────────────────────────────────

    /** The dashboard's {@code StoredFile}. */
    public record StoredFileView(UUID id, String name, String type, long size, Instant uploadedAt) {}

    public record SignedUrlView(String url, Instant expiresAt) {}

    // ── bank transfers ───────────────────────────────────────────────────────────

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ProofRef(UUID id) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BankTransferInput(List<String> invoiceIds, BigDecimal amountSent, String transferDate, String senderBank,
                                    String accountHolder, String bankReference, List<ProofRef> proofs, String note,
                                    String resubmissionOf) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record AllocationView(String invoiceId, String orderId, BigDecimal amountDue, BigDecimal applied,
                                 BigDecimal balanceAfter) {}

    public record TransferEventView(String type, Instant at, String by) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DecisionView(Instant at, String by, BigDecimal amountReceived, BigDecimal unapplied, String rejectionReason,
                               String rejectionNote, String creditNoteId) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record FlagsView(String duplicateOf, String amount) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record BankTransferView(String id, UUID uuid, String paymentReference, List<AllocationView> allocations,
                                   BigDecimal amountDue, BigDecimal amountSent, String currency, String transferDate,
                                   String senderBank, String accountHolder, String bankReference,
                                   List<StoredFileView> proofs, String note, String status, Instant submittedAt,
                                   PersonRef submittedBy, List<TransferEventView> history, DecisionView decision,
                                   String receiptId, String resubmissionOf, String resubmittedAs, FlagsView flags) {}

    public record AdminBankTransferView(@JsonUnwrapped BankTransferView transfer, CompanyRef company) {}

    public record ApproveTransferInput(BigDecimal amountReceived) {}

    public record RejectTransferInput(String reason, String note) {}

    // ── bank details and config ──────────────────────────────────────────────────

    public record BankDetailsView(String bankName, String accountName, String iban, String swift, String currency,
                                  String bankAddress, boolean isTestDetails) {}

    public record PaymentConfigView(boolean stripeEnabled, String publishableKey, String currency, int bankTransferDueDays) {}

    public record AdminPaymentConfigView(boolean stripeEnabled, boolean stripeConfigured, String webhookUrl,
                                         BankDetailsView bankDetails) {}

    // ── card (Stripe) ────────────────────────────────────────────────────────────

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record IntentInput(String purpose, String orderRef, List<String> invoiceIds) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record PaymentIntentView(String id, String clientSecret, BigDecimal amount, long amountMinor, String currency,
                                    String purpose, List<String> invoiceIds, String orderRef, String status,
                                    Instant createdAt, String publishableKey) {}

    /** A card payment's state for the dashboard polling after Stripe.js confirmed it. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record IntentStatusView(String id, String status, String paymentStatus, boolean recorded, BigDecimal amount,
                                   String currency, String purpose, List<String> invoiceIds, String orderRef,
                                   String orderStatus, String failureCode, Instant checkedAt) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CardPaymentView(String id, String reference, Instant at, BigDecimal amount, String currency, String status,
                                  String brand, String last4, String purpose, List<String> invoiceIds, String orderRef,
                                  String failureCode, String paidBy, CompanyRef company) {}
}
