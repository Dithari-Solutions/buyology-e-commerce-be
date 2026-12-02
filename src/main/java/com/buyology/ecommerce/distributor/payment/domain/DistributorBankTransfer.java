package com.buyology.ecommerce.distributor.payment.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A bank transfer a distributor says it sent, with proof, waiting for Dithari's review:
 * submitted → under_review → approved | rejected; withdrawn by the distributor before review starts.
 */
@Entity
@Table(name = "distributor_bank_transfers")
public class DistributorBankTransfer {

    public enum Status {
        SUBMITTED, UNDER_REVIEW, APPROVED, REJECTED, WITHDRAWN;

        public String api() { return name().toLowerCase(); }

        public boolean isOpen() { return this == SUBMITTED || this == UNDER_REVIEW; }

        public static Status fromApi(String value) {
            if (value == null || value.isBlank()) return null;
            try {
                return valueOf(value.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    public enum RejectionReason {
        PROOF_UNREADABLE, AMOUNT_MISMATCH, FUNDS_NOT_RECEIVED, WRONG_REFERENCE, OTHER;

        public String api() { return name().toLowerCase(); }

        public static RejectionReason fromApi(String value) {
            if (value == null || value.isBlank()) return null;
            try {
                return valueOf(value.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    @Id
    @GeneratedValue
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Column(name = "number", nullable = false, length = 30, updatable = false)
    private String number;

    @Column(name = "company_id", nullable = false, updatable = false)
    private UUID companyId;

    /** What the distributor was told to write in the transfer: INV-… or PAY-…. */
    @Column(name = "payment_reference", nullable = false, length = 40)
    private String paymentReference;

    @Column(name = "amount_due", nullable = false, precision = 14, scale = 2)
    private BigDecimal amountDue;

    @Column(name = "amount_sent", nullable = false, precision = 14, scale = 2)
    private BigDecimal amountSent;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "transfer_date", nullable = false)
    private LocalDate transferDate;

    @Column(name = "sender_bank", nullable = false, length = 120)
    private String senderBank;

    @Column(name = "account_holder", nullable = false, length = 120)
    private String accountHolder;

    @Column(name = "bank_reference", nullable = false, length = 40)
    private String bankReference;

    /** Upper case, no spaces, dashes or slashes: for the duplicate check. */
    @Column(name = "bank_reference_normalized", nullable = false, length = 40)
    private String bankReferenceNormalized;

    @Column(name = "note", length = 500)
    private String note;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status = Status.SUBMITTED;

    @Column(name = "submitted_at", nullable = false)
    private Instant submittedAt;

    @Column(name = "submitted_by_member_id", nullable = false)
    private UUID submittedByMemberId;

    @Column(name = "submitted_by_name", nullable = false, length = 160)
    private String submittedByName;

    @Column(name = "review_started_at")
    private Instant reviewStartedAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decided_by")
    private UUID decidedBy;

    @Column(name = "decided_by_name", length = 160)
    private String decidedByName;

    @Column(name = "amount_received", precision = 14, scale = 2)
    private BigDecimal amountReceived;

    /** Money beyond what the invoices owed, held on the account. */
    @Column(name = "unapplied", precision = 14, scale = 2)
    private BigDecimal unapplied;

    @Enumerated(EnumType.STRING)
    @Column(name = "rejection_reason", length = 30)
    private RejectionReason rejectionReason;

    @Column(name = "rejection_note", length = 500)
    private String rejectionNote;

    @Column(name = "receipt_number", length = 30)
    private String receiptNumber;

    @Column(name = "resubmission_of")
    private UUID resubmissionOf;

    @Column(name = "resubmitted_as")
    private UUID resubmittedAs;

    /** Another transfer of this company already used the same bank reference. */
    @Column(name = "duplicate_of")
    private UUID duplicateOf;

    /** "UNDER" or "OVER" when the amount sent differs from the amount due. */
    @Column(name = "amount_flag", length = 10)
    private String amountFlag;

    @Version
    @Column(name = "version", nullable = false)
    private Long version = 0L;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        createdAt = now;
        updatedAt = now;
        if (status == null) status = Status.SUBMITTED;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public UUID getId() { return id; }
    public void setId(UUID id) { this.id = id; }
    public String getNumber() { return number; }
    public void setNumber(String number) { this.number = number; }
    public UUID getCompanyId() { return companyId; }
    public void setCompanyId(UUID companyId) { this.companyId = companyId; }
    public String getPaymentReference() { return paymentReference; }
    public void setPaymentReference(String paymentReference) { this.paymentReference = paymentReference; }
    public BigDecimal getAmountDue() { return amountDue; }
    public void setAmountDue(BigDecimal amountDue) { this.amountDue = amountDue; }
    public BigDecimal getAmountSent() { return amountSent; }
    public void setAmountSent(BigDecimal amountSent) { this.amountSent = amountSent; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public LocalDate getTransferDate() { return transferDate; }
    public void setTransferDate(LocalDate transferDate) { this.transferDate = transferDate; }
    public String getSenderBank() { return senderBank; }
    public void setSenderBank(String senderBank) { this.senderBank = senderBank; }
    public String getAccountHolder() { return accountHolder; }
    public void setAccountHolder(String accountHolder) { this.accountHolder = accountHolder; }
    public String getBankReference() { return bankReference; }
    public void setBankReference(String bankReference) { this.bankReference = bankReference; }
    public String getBankReferenceNormalized() { return bankReferenceNormalized; }
    public void setBankReferenceNormalized(String bankReferenceNormalized) { this.bankReferenceNormalized = bankReferenceNormalized; }
    public String getNote() { return note; }
    public void setNote(String note) { this.note = note; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public Instant getSubmittedAt() { return submittedAt; }
    public void setSubmittedAt(Instant submittedAt) { this.submittedAt = submittedAt; }
    public UUID getSubmittedByMemberId() { return submittedByMemberId; }
    public void setSubmittedByMemberId(UUID submittedByMemberId) { this.submittedByMemberId = submittedByMemberId; }
    public String getSubmittedByName() { return submittedByName; }
    public void setSubmittedByName(String submittedByName) { this.submittedByName = submittedByName; }
    public Instant getReviewStartedAt() { return reviewStartedAt; }
    public void setReviewStartedAt(Instant reviewStartedAt) { this.reviewStartedAt = reviewStartedAt; }
    public Instant getDecidedAt() { return decidedAt; }
    public void setDecidedAt(Instant decidedAt) { this.decidedAt = decidedAt; }
    public UUID getDecidedBy() { return decidedBy; }
    public void setDecidedBy(UUID decidedBy) { this.decidedBy = decidedBy; }
    public String getDecidedByName() { return decidedByName; }
    public void setDecidedByName(String decidedByName) { this.decidedByName = decidedByName; }
    public BigDecimal getAmountReceived() { return amountReceived; }
    public void setAmountReceived(BigDecimal amountReceived) { this.amountReceived = amountReceived; }
    public BigDecimal getUnapplied() { return unapplied; }
    public void setUnapplied(BigDecimal unapplied) { this.unapplied = unapplied; }
    public RejectionReason getRejectionReason() { return rejectionReason; }
    public void setRejectionReason(RejectionReason rejectionReason) { this.rejectionReason = rejectionReason; }
    public String getRejectionNote() { return rejectionNote; }
    public void setRejectionNote(String rejectionNote) { this.rejectionNote = rejectionNote; }
    public String getReceiptNumber() { return receiptNumber; }
    public void setReceiptNumber(String receiptNumber) { this.receiptNumber = receiptNumber; }
    public UUID getResubmissionOf() { return resubmissionOf; }
    public void setResubmissionOf(UUID resubmissionOf) { this.resubmissionOf = resubmissionOf; }
    public UUID getResubmittedAs() { return resubmittedAs; }
    public void setResubmittedAs(UUID resubmittedAs) { this.resubmittedAs = resubmittedAs; }
    public UUID getDuplicateOf() { return duplicateOf; }
    public void setDuplicateOf(UUID duplicateOf) { this.duplicateOf = duplicateOf; }
    public String getAmountFlag() { return amountFlag; }
    public void setAmountFlag(String amountFlag) { this.amountFlag = amountFlag; }
    public Long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
