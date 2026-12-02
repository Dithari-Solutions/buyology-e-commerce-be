package com.buyology.ecommerce.distributor.billing;

import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.notification.DistributorCommerceMailer;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderService;
import com.buyology.ecommerce.distributor.payment.domain.DistributorBankTransfer;
import com.buyology.ecommerce.distributor.payment.domain.DistributorPaymentIntent;
import com.buyology.ecommerce.distributor.payment.repository.DistributorBankTransferRepository;
import com.buyology.ecommerce.distributor.payment.repository.DistributorPaymentIntentRepository;
import com.buyology.ecommerce.store.repository.CountryRepository;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The credit notes of a distributor's account: issuing one (once per source record), applying what is left of
 * it to open invoices, and the views of the account's notes.
 *
 * <p>Applying a note is an invoice payment with method CREDIT_NOTE, recorded by DistributorInvoiceService like
 * any other money, so an invoice it pays off releases its awaiting-payment order the same way.
 */
@Service
public class DistributorCreditNoteService {

    public static final String PREFIX = "CN";

    /** What to issue. {@code sourceRef} names the paid record; a second issue for it returns the first note. */
    public record Issue(UUID companyId, DistributorCreditNote.Source source, String sourceRef, BigDecimal amount,
                        String currency, String memo, UUID orderId, UUID returnId, UUID transferId,
                        UUID paymentIntentId, UUID actorUserId, String actorName) {}

    public record ApplicationView(String invoiceId, BigDecimal amount, Instant at) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CreditNoteView(String id, UUID uuid, Instant issuedAt, BigDecimal amount, String currency, String source,
                                 String sourceRef, String orderId, String rmaId, String transferId, String paymentIntentId,
                                 String appliedToInvoiceId, List<ApplicationView> applications, BigDecimal applied,
                                 BigDecimal remaining, String status, String note) {}

    public record CompanyRef(UUID id, String name, String countryCode) {}

    public record AdminCreditNoteView(@JsonUnwrapped CreditNoteView creditNote, CompanyRef company) {}

    public record ApplyInput(List<String> invoiceIds) {}

    private final DistributorCreditNoteRepository notes;
    private final DistributorInvoiceRepository invoices;
    private final DistributorInvoicePaymentRepository payments;
    private final DistributorInvoiceService invoiceService;
    private final DistributorOrderService orderService;
    private final DistributorOrderRepository orders;
    private final DistributorBankTransferRepository transfers;
    private final DistributorPaymentIntentRepository intents;
    private final DistributorCompanyRepository companies;
    private final CountryRepository countries;
    private final DocumentNumbers numbers;
    private final DistributorNotifier notifier;
    private final DistributorCommerceMailer mailer;
    private final DistributorAudit audit;

    public DistributorCreditNoteService(DistributorCreditNoteRepository notes, DistributorInvoiceRepository invoices,
                                        DistributorInvoicePaymentRepository payments, DistributorInvoiceService invoiceService,
                                        DistributorOrderService orderService, DistributorOrderRepository orders,
                                        DistributorBankTransferRepository transfers, DistributorPaymentIntentRepository intents,
                                        DistributorCompanyRepository companies, CountryRepository countries,
                                        DocumentNumbers numbers, DistributorNotifier notifier, DistributorCommerceMailer mailer,
                                        DistributorAudit audit) {
        this.notes = notes;
        this.invoices = invoices;
        this.payments = payments;
        this.invoiceService = invoiceService;
        this.orderService = orderService;
        this.orders = orders;
        this.transfers = transfers;
        this.intents = intents;
        this.companies = companies;
        this.countries = countries;
        this.numbers = numbers;
        this.notifier = notifier;
        this.mailer = mailer;
        this.audit = audit;
    }

    // ── issuing ─────────────────────────────────────────────────────────────────

    /**
     * Issues a credit note, or returns the one already issued for the same source record. Joins the caller's
     * transaction (the return settling, the transfer being approved, the webhook recording a payment).
     */
    @Transactional
    public DistributorCreditNote issue(Issue request) {
        if (request.companyId() == null || request.source() == null || request.sourceRef() == null
                || request.sourceRef().isBlank()) {
            throw new IllegalArgumentException("A credit note needs a company and the record it pays");
        }
        BigDecimal amount = Money.of(request.amount());
        if (!Money.positive(amount) || amount.compareTo(Money.MAX_AMOUNT) > 0) {
            throw DistributorException.badRequest("invalid_amount", "A credit note is above 0 and at most 10,000,000");
        }
        String ref = cut(request.sourceRef().trim(), 80);
        DistributorCreditNote existing = notes.findBySourceAndSourceRef(request.source(), ref).orElse(null);
        if (existing != null) return existing;
        DistributorCreditNote note = new DistributorCreditNote();
        note.setNumber(numbers.next(PREFIX));
        note.setCompanyId(request.companyId());
        note.setSource(request.source());
        note.setSourceRef(ref);
        note.setAmount(amount);
        note.setApplied(Money.ZERO);
        note.setCurrency(request.currency() == null || request.currency().isBlank() ? "USD" : request.currency());
        note.setOrderId(request.orderId());
        note.setReturnId(request.returnId());
        note.setTransferId(request.transferId());
        note.setPaymentIntentId(request.paymentIntentId());
        note.setMemo(request.memo() == null || request.memo().isBlank() ? null : cut(request.memo().trim(), 500));
        note.setIssuedAt(Instant.now());
        note.setIssuedByUserId(request.actorUserId());
        note.setIssuedByName(request.actorName() == null || request.actorName().isBlank() ? "Dithari" : cut(request.actorName(), 160));
        DistributorCreditNote saved = notes.save(note);
        audit.success("DISTRIBUTOR_CREDIT_NOTE_ISSUE", "DistributorCreditNote", saved.getId(), "number", saved.getNumber(),
                "source", saved.getSource().api(), "amount", saved.getAmount());
        return saved;
    }

    /** Tells the owners and finance about a note, in-app and (by their choice) by email. */
    public void announce(DistributorCreditNote note, String why) {
        Set<String> to = notifier.fanOut(note.getCompanyId(), DistributorNotifier.CREDIT_NOTE_ISSUED,
                DistributorNotifier.params("creditNoteId", note.getNumber(), "amount", note.getAmount(),
                        "currency", note.getCurrency()), "/invoices",
                notifier.team(note.getCompanyId(), (UUID) null, DistributorMember.Role.OWNER, DistributorMember.Role.FINANCE));
        mailer.creditNoteIssued(to, note.getNumber(), note.getAmount(), note.getCurrency(), why, note.remaining());
    }

    // ── applying ────────────────────────────────────────────────────────────────

    /**
     * Applies what is left of the note to {@code targets} (open, with a balance), oldest due first and capped at
     * each balance; the invoices it pays off release their orders. Idempotent per invoice.
     *
     * @return the amount applied now
     */
    @Transactional
    public BigDecimal apply(DistributorCreditNote note, List<DistributorInvoice> targets, Instant at) {
        BigDecimal remaining = note.remaining();
        if (!Money.positive(remaining)) return Money.ZERO;
        List<DistributorInvoice> open = targets.stream()
                .filter(i -> i.getCompanyId().equals(note.getCompanyId()))
                .filter(i -> i.getStatus() == DistributorInvoice.Status.OPEN && i.balance().signum() > 0)
                .filter(i -> Objects.equals(i.getCurrency(), note.getCurrency()))
                .toList();
        if (open.isEmpty()) return Money.ZERO;
        DistributorInvoiceService.Recorded recorded = invoiceService.record(new ArrayList<>(open), remaining,
                new DistributorInvoiceService.PaymentSource(DistributorInvoicePayment.Method.CREDIT_NOTE, note.getNumber(),
                        null, null, null, null, at, note.getId()));
        BigDecimal applied = recorded.allocation().applied().stream()
                .map(PaymentAllocator.Applied::amount).reduce(Money.ZERO, BigDecimal::add);
        if (applied.signum() > 0) {
            note.setApplied(Money.of(note.getApplied()).add(applied));
            notes.save(note);
            audit.success("DISTRIBUTOR_CREDIT_NOTE_APPLY", "DistributorCreditNote", note.getId(), "amount", applied,
                    "count", recorded.allocation().applied().size());
        }
        orderService.releaseAfterPayment(recorded.paidInFull(), note.getNumber());
        return applied;
    }

    /** The distributor (or Dithari) applies a note: to the named invoices, or to every open one, oldest first. */
    @Transactional
    public DistributorCreditNote applyTo(DistributorCreditNote note, List<String> invoiceIds) {
        if (!Money.positive(note.remaining())) {
            throw DistributorException.conflict("credit_note_used", "Nothing is left on this credit note");
        }
        List<DistributorInvoice> targets;
        if (invoiceIds == null || invoiceIds.isEmpty()) {
            targets = invoices.findByCompanyIdAndStatus(note.getCompanyId(), DistributorInvoice.Status.OPEN);
        } else {
            if (invoiceIds.size() > 50) throw DistributorException.invalid("invoiceIds", "Choose up to 50 invoices");
            targets = invoiceService.findAll(note.getCompanyId(), invoiceIds);
            for (DistributorInvoice invoice : targets) {
                if (invoice.getStatus() != DistributorInvoice.Status.OPEN || invoice.balance().signum() <= 0) {
                    throw DistributorException.conflict("invoice_not_payable", "Invoice " + invoice.getNumber()
                            + " has nothing left to pay").with("invoiceId", invoice.getNumber());
                }
            }
        }
        BigDecimal applied = apply(note, targets, Instant.now());
        if (applied.signum() <= 0) {
            throw DistributorException.conflict("invoice_not_payable", "There is no open invoice in "
                    + note.getCurrency() + " to apply it to");
        }
        return note;
    }

    // ── reads ────────────────────────────────────────────────────────────────────

    public DistributorCreditNote find(UUID companyId, String idOrNumber) {
        UUID uuid = parseUuid(idOrNumber);
        return (uuid != null ? notes.findByIdAndCompanyId(uuid, companyId) : notes.findByNumberAndCompanyId(idOrNumber, companyId))
                .orElseThrow(DistributorException::notFound);
    }

    public DistributorCreditNote findAny(String idOrNumber) {
        UUID uuid = parseUuid(idOrNumber);
        return (uuid != null ? notes.findById(uuid) : notes.findByNumber(idOrNumber)).orElseThrow(DistributorException::notFound);
    }

    @Transactional(readOnly = true)
    public List<CreditNoteView> list(UUID companyId) {
        return views(notes.findByCompanyIdOrderByIssuedAtDesc(companyId));
    }

    @Transactional(readOnly = true)
    public CreditNoteView get(UUID companyId, String idOrNumber) {
        return views(List.of(find(companyId, idOrNumber))).get(0);
    }

    @Transactional(readOnly = true)
    public List<AdminCreditNoteView> adminList(UUID companyId) {
        return adminViews(notes.findForAdmin(companyId, PageRequest.of(0, 500)));
    }

    @Transactional(readOnly = true)
    public AdminCreditNoteView adminGet(String idOrNumber) {
        return adminViews(List.of(findAny(idOrNumber))).get(0);
    }

    public Map<UUID, DistributorCreditNote> byIds(Collection<UUID> ids) {
        if (ids == null || ids.isEmpty()) return Map.of();
        return notes.findByIdIn(ids).stream().collect(Collectors.toMap(DistributorCreditNote::getId, Function.identity()));
    }

    /** The overpayment credit notes of these transfers, by transfer id (for the transfer's decision view). */
    public Map<UUID, String> numbersForTransfers(Collection<UUID> transferIds) {
        if (transferIds == null || transferIds.isEmpty()) return Map.of();
        return notes.findByTransferIdIn(transferIds).stream()
                .collect(Collectors.toMap(DistributorCreditNote::getTransferId, DistributorCreditNote::getNumber, (a, b) -> a));
    }

    public List<AdminCreditNoteView> adminViews(List<DistributorCreditNote> list) {
        List<CreditNoteView> views = views(list);
        Map<UUID, DistributorCompany> byId = companies.findAllById(list.stream().map(DistributorCreditNote::getCompanyId)
                .distinct().toList()).stream().collect(Collectors.toMap(DistributorCompany::getId, Function.identity()));
        Map<UUID, String> codes = countries.findAllById(byId.values().stream().map(DistributorCompany::getCountryId)
                .distinct().toList()).stream().collect(Collectors.toMap(c -> c.getId(), c -> c.getCode()));
        List<AdminCreditNoteView> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            DistributorCompany company = byId.get(list.get(i).getCompanyId());
            out.add(new AdminCreditNoteView(views.get(i), company == null ? null
                    : new CompanyRef(company.getId(), company.getName(), codes.get(company.getCountryId()))));
        }
        return out;
    }

    public List<CreditNoteView> views(List<DistributorCreditNote> list) {
        if (list.isEmpty()) return List.of();
        List<UUID> ids = list.stream().map(DistributorCreditNote::getId).toList();
        Map<UUID, List<DistributorInvoicePayment>> applications = payments.findByCreditNoteIdInOrderByPaidAtAsc(ids).stream()
                .collect(Collectors.groupingBy(DistributorInvoicePayment::getCreditNoteId));
        Set<UUID> invoiceIds = applications.values().stream().flatMap(List::stream).map(DistributorInvoicePayment::getInvoiceId)
                .collect(Collectors.toSet());
        Map<UUID, String> invoiceNumbers = invoiceIds.isEmpty() ? Map.of() : invoices.findAllById(invoiceIds).stream()
                .collect(Collectors.toMap(DistributorInvoice::getId, DistributorInvoice::getNumber));
        Map<UUID, String> orderNumbers = orders.findByIdIn(list.stream().map(DistributorCreditNote::getOrderId)
                        .filter(Objects::nonNull).distinct().toList()).stream()
                .collect(Collectors.toMap(DistributorOrder::getId, DistributorOrder::getNumber));
        Map<UUID, String> transferNumbers = transfers.findByIdIn(list.stream().map(DistributorCreditNote::getTransferId)
                        .filter(Objects::nonNull).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(DistributorBankTransfer::getId, DistributorBankTransfer::getNumber));
        Map<UUID, String> intentIds = intents.findAllById(list.stream().map(DistributorCreditNote::getPaymentIntentId)
                        .filter(Objects::nonNull).distinct().toList()).stream()
                .filter(i -> i.getStripePaymentIntentId() != null)
                .collect(Collectors.toMap(DistributorPaymentIntent::getId, DistributorPaymentIntent::getStripePaymentIntentId));
        List<CreditNoteView> out = new ArrayList<>();
        for (DistributorCreditNote note : list) {
            List<ApplicationView> apps = applications.getOrDefault(note.getId(), List.of()).stream()
                    .sorted(Comparator.comparing(DistributorInvoicePayment::getPaidAt))
                    .map(p -> new ApplicationView(invoiceNumbers.get(p.getInvoiceId()), Money.of(p.getAmount()), p.getPaidAt()))
                    .toList();
            BigDecimal remaining = note.remaining();
            out.add(new CreditNoteView(note.getNumber(), note.getId(), note.getIssuedAt(), Money.of(note.getAmount()),
                    note.getCurrency(), note.getSource().api(), note.displayRef(),
                    note.getOrderId() == null ? null : orderNumbers.get(note.getOrderId()),
                    note.getSource() == DistributorCreditNote.Source.RETURN ? note.getSourceRef() : null,
                    note.getTransferId() == null ? null : transferNumbers.get(note.getTransferId()),
                    note.getPaymentIntentId() == null ? null : intentIds.get(note.getPaymentIntentId()),
                    apps.isEmpty() ? null : apps.get(0).invoiceId(), apps, Money.of(note.getApplied()), remaining,
                    remaining.signum() > 0 ? "open" : "used", note.getMemo()));
        }
        return out;
    }

    static UUID parseUuid(String value) {
        if (value == null || value.length() != 36) return null;
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String cut(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }
}
