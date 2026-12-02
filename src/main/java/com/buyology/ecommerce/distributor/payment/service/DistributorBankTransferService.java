package com.buyology.ecommerce.distributor.payment.service;

import com.buyology.ecommerce.common.utils.BusinessZone;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.billing.DistributorInvoice;
import com.buyology.ecommerce.distributor.billing.DistributorInvoicePayment;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceService;
import com.buyology.ecommerce.distributor.billing.PaymentAllocator;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DistributorMailer;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.order.OrderDtos.PersonRef;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderService;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.AdminBankTransferView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.AllocationView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.BankTransferInput;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.BankTransferView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.DecisionView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.FlagsView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.ProofRef;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.TransferEventView;
import com.buyology.ecommerce.distributor.payment.domain.DistributorBankTransfer;
import com.buyology.ecommerce.distributor.payment.domain.DistributorBankTransferAllocation;
import com.buyology.ecommerce.distributor.payment.domain.DistributorBankTransferEvent;
import com.buyology.ecommerce.distributor.payment.domain.DistributorFile;
import com.buyology.ecommerce.distributor.payment.repository.DistributorBankTransferAllocationRepository;
import com.buyology.ecommerce.distributor.payment.repository.DistributorBankTransferEventRepository;
import com.buyology.ecommerce.distributor.payment.repository.DistributorBankTransferRepository;
import com.buyology.ecommerce.distributor.payment.repository.DistributorFileRepository;
import com.buyology.ecommerce.store.repository.CountryRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Bank transfers with proof: the distributor submits (or withdraws, or resubmits after a rejection), and
 * Dithari reviews. Approval records the amount actually received on the transfer's invoices, oldest due
 * date first, partial payments allowed, and releases the orders it pays off.
 */
@Service
public class DistributorBankTransferService {

    /** Who reviews transfers on the Dithari side, as the timeline shows it to distributors. */
    public static final String DITHARI_REVIEWER = "Dithari finance";
    public static final int MAX_PROOFS = 3;
    private static final Pattern REFERENCE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9 \\-/]{3,39}");

    private final DistributorBankTransferRepository transfers;
    private final DistributorBankTransferAllocationRepository allocations;
    private final DistributorBankTransferEventRepository events;
    private final DistributorFileRepository files;
    private final DistributorFileService fileService;
    private final DistributorInvoiceRepository invoices;
    private final DistributorInvoiceService invoiceService;
    private final DistributorOrderRepository orders;
    private final DistributorOrderService orderService;
    private final DistributorCompanyRepository companies;
    private final CountryRepository countries;
    private final DocumentNumbers numbers;
    private final DistributorMailer mailer;
    private final DistributorAudit audit;
    private final DistributorProperties props;
    private final com.buyology.ecommerce.distributor.notification.DistributorNotifier notifier;
    private final com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService creditNotes;
    private final com.buyology.ecommerce.distributor.config.DistributorPolicyProperties policy;

    public DistributorBankTransferService(DistributorBankTransferRepository transfers,
                                          DistributorBankTransferAllocationRepository allocations,
                                          DistributorBankTransferEventRepository events, DistributorFileRepository files,
                                          DistributorFileService fileService, DistributorInvoiceRepository invoices,
                                          DistributorInvoiceService invoiceService, DistributorOrderRepository orders,
                                          DistributorOrderService orderService, DistributorCompanyRepository companies,
                                          CountryRepository countries, DocumentNumbers numbers, DistributorMailer mailer,
                                          DistributorAudit audit, DistributorProperties props,
                                          com.buyology.ecommerce.distributor.notification.DistributorNotifier notifier,
                                          com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService creditNotes,
                                          com.buyology.ecommerce.distributor.config.DistributorPolicyProperties policy) {
        this.notifier = notifier;
        this.creditNotes = creditNotes;
        this.policy = policy;
        this.transfers = transfers;
        this.allocations = allocations;
        this.events = events;
        this.files = files;
        this.fileService = fileService;
        this.invoices = invoices;
        this.invoiceService = invoiceService;
        this.orders = orders;
        this.orderService = orderService;
        this.companies = companies;
        this.countries = countries;
        this.numbers = numbers;
        this.mailer = mailer;
        this.audit = audit;
        this.props = props;
    }

    // ── distributor ──────────────────────────────────────────────────────────────

    @Transactional
    public BankTransferView submit(DistributorPrincipal principal, BankTransferInput input) {
        Fields fields = validate(input, LocalDate.now(BusinessZone.ID));
        List<DistributorInvoice> targets = invoiceService.findAll(principal.companyId(), fields.invoiceIds());
        for (DistributorInvoice invoice : targets) {
            if (invoice.getStatus() != DistributorInvoice.Status.OPEN || invoice.balance().signum() <= 0) {
                throw DistributorException.conflict("invoice_not_payable", "Invoice " + invoice.getNumber() + " has nothing left to pay")
                        .with("invoiceId", invoice.getNumber());
            }
        }
        List<DistributorFile> proofs = files.findByCompanyIdAndIdIn(principal.companyId(), fields.proofIds());
        if (proofs.size() != fields.proofIds().size()
                || proofs.stream().anyMatch(f -> f.getTransferId() != null || f.getPurpose() != DistributorFile.Purpose.BANK_TRANSFER_PROOF)) {
            throw DistributorException.badRequest("transfer_proof_required", "Upload the proof files again").with("field", "proofs");
        }
        DistributorBankTransfer previous = null;
        if (fields.resubmissionOf() != null) {
            previous = find(principal.companyId(), fields.resubmissionOf());
            if (previous.getStatus() != DistributorBankTransfer.Status.REJECTED || previous.getResubmittedAs() != null) {
                throw DistributorException.conflict("cannot_resubmit", "Only a rejected transfer can be submitted again, once");
            }
        }

        Instant now = Instant.now();
        BigDecimal amountDue = targets.stream().map(DistributorInvoice::balance).reduce(Money.ZERO, BigDecimal::add);
        DistributorBankTransfer transfer = new DistributorBankTransfer();
        transfer.setNumber(numbers.next(DocumentNumbers.BANK_TRANSFER));
        transfer.setCompanyId(principal.companyId());
        transfer.setPaymentReference(PaymentReference.forInvoices(targets.stream().map(DistributorInvoice::getNumber).toList()));
        transfer.setAmountDue(Money.of(amountDue));
        transfer.setAmountSent(Money.of(fields.amountSent()));
        transfer.setCurrency(props.getCurrency());
        transfer.setTransferDate(fields.transferDate());
        transfer.setSenderBank(fields.senderBank());
        transfer.setAccountHolder(fields.accountHolder());
        transfer.setBankReference(fields.bankReference());
        String normalized = PaymentReference.normalizeBankReference(fields.bankReference());
        transfer.setBankReferenceNormalized(normalized);
        transfer.setNote(fields.note());
        transfer.setStatus(DistributorBankTransfer.Status.SUBMITTED);
        transfer.setSubmittedAt(now);
        transfer.setSubmittedByMemberId(principal.memberId());
        transfer.setSubmittedByName(principal.name());
        transfer.setResubmissionOf(previous == null ? null : previous.getId());
        transfers.findFirstByCompanyIdAndBankReferenceNormalizedAndStatusNotOrderBySubmittedAtAsc(principal.companyId(),
                normalized, DistributorBankTransfer.Status.WITHDRAWN).ifPresent(dup -> transfer.setDuplicateOf(dup.getId()));
        int compare = transfer.getAmountSent().compareTo(transfer.getAmountDue());
        transfer.setAmountFlag(compare < 0 ? "UNDER" : compare > 0 ? "OVER" : null);
        DistributorBankTransfer saved = transfers.save(transfer);

        allocations.saveAll(targets.stream()
                .map(invoice -> new DistributorBankTransferAllocation(saved.getId(), invoice.getId(), invoice.balance())).toList());
        for (DistributorFile proof : proofs) {
            proof.setTransferId(saved.getId());
        }
        files.saveAll(proofs);
        events.save(new DistributorBankTransferEvent(saved.getId(), "submitted", now, principal.name(), principal.userId()));
        if (previous != null) {
            previous.setResubmittedAs(saved.getId());
            transfers.save(previous);
            events.save(new DistributorBankTransferEvent(previous.getId(), "resubmitted", now, principal.name(), principal.userId()));
        }
        audit.success("DISTRIBUTOR_TRANSFER_SUBMIT", DistributorAudit.BANK_TRANSFER, saved.getId(), "transfer", saved.getNumber(),
                "amount", saved.getAmountSent(), "count", targets.size());
        DistributorCompany company = companies.findById(principal.companyId()).orElseThrow(DistributorException::notFound);
        Set<String> to = notifier.fanOut(principal.companyId(),
                com.buyology.ecommerce.distributor.notification.DistributorNotifier.BANK_TRANSFER_SUBMITTED,
                com.buyology.ecommerce.distributor.notification.DistributorNotifier.params("transferId", saved.getNumber(),
                        "amount", saved.getAmountSent(), "currency", saved.getCurrency()),
                "/payments/bank-transfers/" + saved.getNumber(),
                notifier.team(principal.companyId(), (UUID) null, DistributorMember.Role.OWNER, DistributorMember.Role.FINANCE));
        mailer.bankTransferReceived(to, company.getName(), saved.getNumber(), saved.getAmountSent(), saved.getCurrency());
        return views(List.of(saved)).get(0);
    }

    @Transactional
    public BankTransferView withdraw(DistributorPrincipal principal, String idOrNumber) {
        DistributorBankTransfer transfer = find(principal.companyId(), idOrNumber);
        if (!principal.can(com.buyology.ecommerce.distributor.access.DistributorAction.INVOICES_PAY)
                && !transfer.getSubmittedByMemberId().equals(principal.memberId())) {
            // A buyer allowed to submit proofs (the owner's policy) withdraws only their own.
            throw DistributorException.forbidden();
        }
        if (transfer.getStatus() != DistributorBankTransfer.Status.SUBMITTED) {
            throw DistributorException.conflict("cannot_withdraw", "A transfer can be withdrawn only before its review starts");
        }
        transfer.setStatus(DistributorBankTransfer.Status.WITHDRAWN);
        transfers.save(transfer);
        events.save(new DistributorBankTransferEvent(transfer.getId(), "withdrawn", Instant.now(), principal.name(), principal.userId()));
        audit.success("DISTRIBUTOR_TRANSFER_WITHDRAW", DistributorAudit.BANK_TRANSFER, transfer.getId());
        return views(List.of(transfer)).get(0);
    }

    @Transactional(readOnly = true)
    public List<BankTransferView> list(UUID companyId, String status) {
        DistributorBankTransfer.Status filter = DistributorBankTransfer.Status.fromApi(status);
        if (status != null && !status.isBlank() && filter == null) throw DistributorException.invalid("status", "Unknown status");
        return views(filter == null ? transfers.findByCompanyIdOrderBySubmittedAtDesc(companyId)
                : transfers.findByCompanyIdAndStatusOrderBySubmittedAtDesc(companyId, filter));
    }

    @Transactional(readOnly = true)
    public BankTransferView get(UUID companyId, String idOrNumber) {
        return views(List.of(find(companyId, idOrNumber))).get(0);
    }

    @Transactional(readOnly = true)
    public SignedUrlView proofUrl(UUID companyId, String transferIdOrNumber, UUID fileId) {
        DistributorBankTransfer transfer = find(companyId, transferIdOrNumber);
        DistributorFile file = files.findByIdAndCompanyId(fileId, companyId)
                .filter(f -> transfer.getId().equals(f.getTransferId()))
                .orElseThrow(DistributorException::notFound);
        return fileService.sign(file);
    }

    // ── Dithari review ───────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AdminBankTransferView> adminList(UUID companyId, String status) {
        DistributorBankTransfer.Status filter = DistributorBankTransfer.Status.fromApi(status);
        if (status != null && !status.isBlank() && filter == null) throw DistributorException.invalid("status", "Unknown status");
        return adminViews(transfers.findForAdmin(companyId, filter, PageRequest.of(0, 500)));
    }

    @Transactional(readOnly = true)
    public AdminBankTransferView adminGet(String idOrNumber) {
        return adminViews(List.of(findAny(idOrNumber))).get(0);
    }

    @Transactional(readOnly = true)
    public SignedUrlView adminProofUrl(String idOrNumber, UUID fileId) {
        DistributorBankTransfer transfer = findAny(idOrNumber);
        DistributorFile file = files.findById(fileId).filter(f -> transfer.getId().equals(f.getTransferId()))
                .orElseThrow(DistributorException::notFound);
        return fileService.sign(file);
    }

    @Transactional
    public AdminBankTransferView startReview(String idOrNumber, UUID adminId) {
        DistributorBankTransfer transfer = findAny(idOrNumber);
        if (transfer.getStatus() != DistributorBankTransfer.Status.SUBMITTED) {
            throw DistributorException.conflict("not_open", "Only a submitted transfer can be taken into review");
        }
        Instant now = Instant.now();
        transfer.setStatus(DistributorBankTransfer.Status.UNDER_REVIEW);
        transfer.setReviewStartedAt(now);
        transfers.save(transfer);
        events.save(new DistributorBankTransferEvent(transfer.getId(), "under_review", now, DITHARI_REVIEWER, adminId));
        audit.success("DISTRIBUTOR_TRANSFER_REVIEW", DistributorAudit.BANK_TRANSFER, transfer.getId());
        return adminViews(List.of(transfer)).get(0);
    }

    /**
     * Records what Dithari's bank received on the transfer's invoices, oldest due date first and capped at
     * each balance; what is left over is reported as unapplied. Paid-off invoices release their orders.
     */
    @Transactional
    public AdminBankTransferView approve(String idOrNumber, BigDecimal amountReceived, UUID adminId) {
        DistributorBankTransfer transfer = findAny(idOrNumber);
        if (!transfer.getStatus().isOpen()) {
            throw DistributorException.conflict("not_open", "This transfer was already decided or withdrawn");
        }
        if (!Money.positive(amountReceived) || amountReceived.compareTo(Money.MAX_AMOUNT) > 0 || !Money.hasCents(amountReceived)) {
            throw DistributorException.badRequest("invalid_amount", "Enter the amount received, above 0 with at most 2 decimals");
        }
        Instant now = Instant.now();
        List<DistributorBankTransferAllocation> rows = allocations.findByTransferId(transfer.getId());
        Map<UUID, DistributorInvoice> invoicesById = invoices.findAllById(rows.stream()
                        .map(DistributorBankTransferAllocation::getInvoiceId).toList()).stream()
                .collect(Collectors.toMap(DistributorInvoice::getId, Function.identity()));
        DistributorInvoiceService.Recorded recorded = invoiceService.record(new ArrayList<>(invoicesById.values()),
                Money.of(amountReceived), new DistributorInvoiceService.PaymentSource(DistributorInvoicePayment.Method.BANK_TRANSFER,
                        transfer.getBankReference(), transfer.getId(), null, null, null, now));
        Map<UUID, PaymentAllocator.Applied> appliedByInvoice = recorded.allocation().applied().stream()
                .collect(Collectors.toMap(a -> a.invoice().getId(), Function.identity()));
        for (DistributorBankTransferAllocation row : rows) {
            PaymentAllocator.Applied applied = appliedByInvoice.get(row.getInvoiceId());
            DistributorInvoice invoice = invoicesById.get(row.getInvoiceId());
            row.setApplied(applied == null ? Money.ZERO : applied.amount());
            row.setBalanceAfter(invoice == null ? Money.ZERO : invoice.balance());
        }
        allocations.saveAll(rows);
        transfer.setStatus(DistributorBankTransfer.Status.APPROVED);
        transfer.setAmountReceived(Money.of(amountReceived));
        transfer.setUnapplied(recorded.allocation().unapplied());
        transfer.setDecidedAt(now);
        transfer.setDecidedBy(adminId);
        transfer.setDecidedByName(DITHARI_REVIEWER);
        transfer.setReceiptNumber(numbers.next(DocumentNumbers.RECEIPT));
        transfers.save(transfer);
        events.save(new DistributorBankTransferEvent(transfer.getId(), "approved", now, DITHARI_REVIEWER, adminId));
        orderService.releaseAfterPayment(recorded.paidInFull(), transfer.getBankReference());
        // Money beyond what the invoices owed is the distributor's: account credit, not just a figure in a log
        // (DISTRIBUTOR_OVERPAYMENT_TO_CREDIT). One note per transfer, so a repeated approval cannot credit twice.
        com.buyology.ecommerce.distributor.billing.DistributorCreditNote credit = null;
        if (policy.isOverpaymentToCredit() && Money.positive(transfer.getUnapplied())) {
            credit = creditNotes.issue(new com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService.Issue(
                    transfer.getCompanyId(), com.buyology.ecommerce.distributor.billing.DistributorCreditNote.Source.OVERPAYMENT,
                    transfer.getNumber(), transfer.getUnapplied(), transfer.getCurrency(),
                    "Received beyond the invoices of bank transfer " + transfer.getNumber(), null, null, transfer.getId(),
                    null, adminId, DITHARI_REVIEWER));
        }
        audit.success("DISTRIBUTOR_TRANSFER_APPROVE", DistributorAudit.BANK_TRANSFER, transfer.getId(),
                "amount", transfer.getAmountReceived(), "unapplied", transfer.getUnapplied(), "count", recorded.paidInFull().size(),
                "creditNote", credit == null ? null : credit.getNumber());
        mailer.bankTransferApproved(recipients(transfer,
                        com.buyology.ecommerce.distributor.notification.DistributorNotifier.BANK_TRANSFER_APPROVED,
                        com.buyology.ecommerce.distributor.notification.DistributorNotifier.params("transferId", transfer.getNumber(),
                                "amount", transfer.getAmountReceived(), "currency", transfer.getCurrency(),
                                "receiptId", transfer.getReceiptNumber())),
                transfer.getNumber(), transfer.getAmountReceived(), transfer.getCurrency(),
                transfer.getReceiptNumber());
        if (credit != null) creditNotes.announce(credit, "money received beyond the invoices of bank transfer " + transfer.getNumber());
        return adminViews(List.of(transfer)).get(0);
    }

    @Transactional
    public AdminBankTransferView reject(String idOrNumber, String rawReason, String rawNote, UUID adminId) {
        DistributorBankTransfer transfer = findAny(idOrNumber);
        if (!transfer.getStatus().isOpen()) {
            throw DistributorException.conflict("not_open", "This transfer was already decided or withdrawn");
        }
        DistributorBankTransfer.RejectionReason reason = DistributorBankTransfer.RejectionReason.fromApi(rawReason);
        if (reason == null) throw DistributorException.badRequest("reason_required", "Choose a rejection reason");
        String note = rawNote == null || rawNote.isBlank() ? null : rawNote.trim();
        if (reason == DistributorBankTransfer.RejectionReason.OTHER && note == null) {
            throw DistributorException.badRequest("reason_required", "Explain the reason");
        }
        if (note != null && note.length() > 500) throw DistributorException.badRequest("reason_too_long", "The note is 500 characters at most");
        Instant now = Instant.now();
        transfer.setStatus(DistributorBankTransfer.Status.REJECTED);
        transfer.setRejectionReason(reason);
        transfer.setRejectionNote(note);
        transfer.setDecidedAt(now);
        transfer.setDecidedBy(adminId);
        transfer.setDecidedByName(DITHARI_REVIEWER);
        transfers.save(transfer);
        events.save(new DistributorBankTransferEvent(transfer.getId(), "rejected", now, DITHARI_REVIEWER, adminId));
        audit.success("DISTRIBUTOR_TRANSFER_REJECT", DistributorAudit.BANK_TRANSFER, transfer.getId(), "to", reason.api());
        mailer.bankTransferRejected(recipients(transfer,
                        com.buyology.ecommerce.distributor.notification.DistributorNotifier.BANK_TRANSFER_REJECTED,
                        com.buyology.ecommerce.distributor.notification.DistributorNotifier.params("transferId", transfer.getNumber(),
                                "reason", reason.api())),
                transfer.getNumber(), reason.api(), note);
        return adminViews(List.of(transfer)).get(0);
    }

    // ── validation ───────────────────────────────────────────────────────────────

    record Fields(List<String> invoiceIds, BigDecimal amountSent, LocalDate transferDate, String senderBank,
                  String accountHolder, String bankReference, List<UUID> proofIds, String note, String resubmissionOf) {}

    /** The dashboard's {@code createBankTransferSchema}, with its issue codes prefixed "transfer_". */
    static Fields validate(BankTransferInput input, LocalDate today) {
        if (input == null) throw issue("transfer_invoices_required");
        List<String> invoiceIds = input.invoiceIds() == null ? List.of()
                : input.invoiceIds().stream().filter(Objects::nonNull).map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
        if (invoiceIds.isEmpty()) throw issue("transfer_invoices_required");
        if (invoiceIds.size() > 20 || invoiceIds.stream().anyMatch(s -> s.length() > 40)) throw issue("transfer_too_long");
        BigDecimal amount = input.amountSent();
        if (amount == null) throw issue("transfer_amount_required");
        if (amount.signum() <= 0 || !Money.hasCents(amount)) throw issue("transfer_amount_invalid");
        if (amount.compareTo(Money.MAX_AMOUNT) > 0) throw issue("transfer_amount_too_large");
        if (input.transferDate() == null || !input.transferDate().matches("\\d{4}-\\d{2}-\\d{2}")) throw issue("transfer_date_required");
        LocalDate date;
        try {
            date = LocalDate.parse(input.transferDate());
        } catch (DateTimeParseException e) {
            throw issue("transfer_date_required");
        }
        if (date.isAfter(today)) throw issue("transfer_date_future");
        if (date.isBefore(today.minusDays(365))) throw issue("transfer_date_too_old");
        String bank = text(input.senderBank(), "transfer_bank_required");
        String holder = text(input.accountHolder(), "transfer_holder_required");
        String reference = input.bankReference() == null ? "" : input.bankReference().trim();
        if (reference.isEmpty()) throw issue("transfer_reference_required");
        if (reference.length() > 40) throw issue("transfer_too_long");
        if (!REFERENCE.matcher(reference).matches()) throw issue("transfer_reference_format");
        List<UUID> proofIds = input.proofs() == null ? List.of()
                : input.proofs().stream().filter(Objects::nonNull).map(ProofRef::id).filter(Objects::nonNull).distinct().toList();
        if (proofIds.isEmpty()) throw issue("transfer_proof_required");
        if (proofIds.size() > MAX_PROOFS) throw issue("transfer_proof_too_many");
        String note = input.note() == null || input.note().isBlank() ? null : input.note().trim();
        if (note != null && note.length() > 500) throw issue("transfer_too_long");
        String resubmission = input.resubmissionOf() == null || input.resubmissionOf().isBlank() ? null : input.resubmissionOf().trim();
        if (resubmission != null && resubmission.length() > 40) throw issue("transfer_too_long");
        return new Fields(invoiceIds, Money.of(amount), date, bank, holder, reference, proofIds, note, resubmission);
    }

    private static String text(String value, String requiredCode) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.length() < 2) throw issue(requiredCode);
        if (trimmed.length() > 120) throw issue("transfer_too_long");
        return trimmed;
    }

    private static DistributorException issue(String code) {
        return DistributorException.badRequest(code, "Check the bank transfer details (" + code + ")");
    }

    // ── helpers and views ────────────────────────────────────────────────────────

    private DistributorBankTransfer find(UUID companyId, String idOrNumber) {
        UUID uuid = parseUuid(idOrNumber);
        return (uuid != null ? transfers.findByIdAndCompanyId(uuid, companyId) : transfers.findByNumberAndCompanyId(idOrNumber, companyId))
                .orElseThrow(DistributorException::notFound);
    }

    private DistributorBankTransfer findAny(String idOrNumber) {
        UUID uuid = parseUuid(idOrNumber);
        return (uuid != null ? transfers.findById(uuid) : transfers.findByNumber(idOrNumber)).orElseThrow(DistributorException::notFound);
    }

    /** Owners, finance and the submitter: a feed entry each, and the addresses that keep this email. */
    private Set<String> recipients(DistributorBankTransfer transfer, String event, Map<String, Object> params) {
        return notifier.fanOut(transfer.getCompanyId(), event, params, "/payments/bank-transfers/" + transfer.getNumber(),
                notifier.team(transfer.getCompanyId(), transfer.getSubmittedByMemberId(), DistributorMember.Role.OWNER,
                        DistributorMember.Role.FINANCE));
    }

    private List<AdminBankTransferView> adminViews(List<DistributorBankTransfer> list) {
        List<BankTransferView> views = views(list);
        Map<UUID, DistributorCompany> companyById = companies.findAllById(list.stream().map(DistributorBankTransfer::getCompanyId)
                .distinct().toList()).stream().collect(Collectors.toMap(DistributorCompany::getId, Function.identity()));
        Map<UUID, String> codes = countries.findAllById(companyById.values().stream().map(DistributorCompany::getCountryId)
                .distinct().toList()).stream().collect(Collectors.toMap(c -> c.getId(), c -> c.getCode()));
        List<AdminBankTransferView> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            DistributorCompany company = companyById.get(list.get(i).getCompanyId());
            out.add(new AdminBankTransferView(views.get(i), company == null ? null
                    : new CompanyRef(company.getId(), company.getName(), codes.get(company.getCountryId()))));
        }
        return out;
    }

    List<BankTransferView> views(List<DistributorBankTransfer> list) {
        if (list.isEmpty()) return List.of();
        List<UUID> ids = list.stream().map(DistributorBankTransfer::getId).toList();
        Map<UUID, List<DistributorBankTransferAllocation>> allocationsByTransfer = allocations.findByTransferIdIn(ids).stream()
                .collect(Collectors.groupingBy(DistributorBankTransferAllocation::getTransferId));
        Map<UUID, List<DistributorBankTransferEvent>> eventsByTransfer = events.findByTransferIdInOrderByOccurredAtAsc(ids).stream()
                .collect(Collectors.groupingBy(DistributorBankTransferEvent::getTransferId));
        Map<UUID, List<DistributorFile>> filesByTransfer = files.findByTransferIdInOrderByCreatedAtAsc(ids).stream()
                .collect(Collectors.groupingBy(DistributorFile::getTransferId));
        Set<UUID> invoiceIds = allocationsByTransfer.values().stream().flatMap(List::stream)
                .map(DistributorBankTransferAllocation::getInvoiceId).collect(Collectors.toSet());
        Map<UUID, DistributorInvoice> invoiceById = invoiceIds.isEmpty() ? Map.of() : invoices.findAllById(invoiceIds).stream()
                .collect(Collectors.toMap(DistributorInvoice::getId, Function.identity()));
        Map<UUID, String> orderNumbers = invoiceById.isEmpty() ? Map.of() : orders.findByIdIn(invoiceById.values().stream()
                .map(DistributorInvoice::getOrderId).distinct().toList()).stream()
                .collect(Collectors.toMap(DistributorOrder::getId, DistributorOrder::getNumber));
        Set<UUID> linked = new LinkedHashSet<>();
        list.forEach(t -> {
            if (t.getResubmissionOf() != null) linked.add(t.getResubmissionOf());
            if (t.getResubmittedAs() != null) linked.add(t.getResubmittedAs());
            if (t.getDuplicateOf() != null) linked.add(t.getDuplicateOf());
        });
        Map<UUID, String> transferNumbers = linked.isEmpty() ? Map.of() : transfers.findByIdIn(linked).stream()
                .collect(Collectors.toMap(DistributorBankTransfer::getId, DistributorBankTransfer::getNumber));
        Map<UUID, String> creditNoteNumbers = creditNotes.numbersForTransfers(ids);

        List<BankTransferView> out = new ArrayList<>();
        for (DistributorBankTransfer t : list) {
            List<AllocationView> allocationViews = allocationsByTransfer.getOrDefault(t.getId(), List.of()).stream().map(a -> {
                DistributorInvoice invoice = invoiceById.get(a.getInvoiceId());
                return new AllocationView(invoice == null ? null : invoice.getNumber(),
                        invoice == null ? null : orderNumbers.get(invoice.getOrderId()), a.getAmountDue(), a.getApplied(),
                        a.getBalanceAfter());
            }).toList();
            DecisionView decision = t.getDecidedAt() == null ? null : new DecisionView(t.getDecidedAt(), t.getDecidedByName(),
                    t.getAmountReceived(), t.getUnapplied(), t.getRejectionReason() == null ? null : t.getRejectionReason().api(),
                    t.getRejectionNote(), creditNoteNumbers.get(t.getId()));
            FlagsView flags = new FlagsView(t.getDuplicateOf() == null ? null : transferNumbers.get(t.getDuplicateOf()),
                    t.getAmountFlag() == null ? null : t.getAmountFlag().toLowerCase());
            out.add(new BankTransferView(t.getNumber(), t.getId(), t.getPaymentReference(), allocationViews, t.getAmountDue(),
                    t.getAmountSent(), t.getCurrency(), t.getTransferDate().toString(), t.getSenderBank(), t.getAccountHolder(),
                    t.getBankReference(), filesByTransfer.getOrDefault(t.getId(), List.of()).stream()
                    .map(DistributorFileService::view).toList(), t.getNote(), t.getStatus().api(), t.getSubmittedAt(),
                    new PersonRef(t.getSubmittedByMemberId(), t.getSubmittedByName()),
                    eventsByTransfer.getOrDefault(t.getId(), List.of()).stream()
                            .map(e -> new TransferEventView(e.getType(), e.getOccurredAt(), e.getByName())).toList(),
                    decision, t.getReceiptNumber(),
                    t.getResubmissionOf() == null ? null : transferNumbers.get(t.getResubmissionOf()),
                    t.getResubmittedAs() == null ? null : transferNumbers.get(t.getResubmittedAs()), flags));
        }
        return out;
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.length() != 36) return null;
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
