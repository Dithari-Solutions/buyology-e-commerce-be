package com.buyology.ecommerce.distributor.billing;

import com.buyology.ecommerce.distributor.billing.BillingDtos.AgingView;
import com.buyology.ecommerce.distributor.billing.BillingDtos.BillToView;
import com.buyology.ecommerce.distributor.billing.BillingDtos.CreditSummaryView;
import com.buyology.ecommerce.distributor.billing.BillingDtos.InvoiceLineView;
import com.buyology.ecommerce.distributor.billing.BillingDtos.InvoicePaymentView;
import com.buyology.ecommerce.distributor.billing.BillingDtos.InvoiceView;
import com.buyology.ecommerce.distributor.billing.BillingDtos.StatementEntryView;
import com.buyology.ecommerce.distributor.billing.BillingDtos.StatementView;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.order.OrderDtos.AddressView;
import com.buyology.ecommerce.distributor.order.OrderDtos.CardView;
import com.buyology.ecommerce.distributor.order.OrderDtos.TotalsView;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderLine;
import com.buyology.ecommerce.distributor.order.domain.DistributorPaymentMethod;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderLineRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.payment.domain.DistributorBankTransfer;
import com.buyology.ecommerce.distributor.payment.repository.DistributorBankTransferRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Invoices (one per order), the payments recorded on them, the statement of account and the credit
 * summary. Recording a payment is idempotent per source: the same transfer or PaymentIntent never pays
 * one invoice twice.
 */
@Service
public class DistributorInvoiceService {

    /** An order may not go on account while any invoice is this many days late (the dashboard's rule). */
    public static final int MAX_DAYS_OVERDUE_FOR_ACCOUNT = 30;

    /** Where money came from, as it is stored on each invoice payment. */
    public record PaymentSource(DistributorInvoicePayment.Method method, String reference, UUID transferId,
                                String stripePaymentIntentId, String cardBrand, String cardLast4, Instant at,
                                UUID creditNoteId) {
        /** Money that arrived (a transfer or a card): no credit note. */
        public PaymentSource(DistributorInvoicePayment.Method method, String reference, UUID transferId,
                             String stripePaymentIntentId, String cardBrand, String cardLast4, Instant at) {
            this(method, reference, transferId, stripePaymentIntentId, cardBrand, cardLast4, at, null);
        }
    }

    /** What recording a payment did: per invoice, and the invoices it paid off. */
    public record Recorded(PaymentAllocator.Allocation allocation, List<DistributorInvoice> paidInFull) {}

    public record CreditState(BigDecimal limit, BigDecimal used, BigDecimal available, long maxDaysOverdue, int termDays) {}

    private final DistributorInvoiceRepository invoices;
    private final DistributorInvoicePaymentRepository payments;
    private final DistributorOrderRepository orders;
    private final DistributorOrderLineRepository orderLines;
    private final DistributorBankTransferRepository transfers;
    private final DocumentNumbers numbers;
    private final DistributorProperties props;
    private final DistributorAudit audit;
    private final DistributorCreditNoteRepository creditNotes;

    public DistributorInvoiceService(DistributorInvoiceRepository invoices, DistributorInvoicePaymentRepository payments,
                                     DistributorOrderRepository orders, DistributorOrderLineRepository orderLines,
                                     DistributorBankTransferRepository transfers, DocumentNumbers numbers,
                                     DistributorProperties props, DistributorAudit audit,
                                     DistributorCreditNoteRepository creditNotes) {
        this.creditNotes = creditNotes;
        this.invoices = invoices;
        this.payments = payments;
        this.orders = orders;
        this.orderLines = orderLines;
        this.transfers = transfers;
        this.numbers = numbers;
        this.props = props;
        this.audit = audit;
    }

    // ── issue / void ─────────────────────────────────────────────────────────────

    /** The order's invoice, due now for card, in the bank-transfer window, or on the company's terms. */
    public DistributorInvoice issueFor(DistributorOrder order, DistributorCompany company, Instant now) {
        DistributorInvoice invoice = new DistributorInvoice();
        invoice.setNumber(numbers.next(DocumentNumbers.INVOICE));
        invoice.setCompanyId(order.getCompanyId());
        invoice.setOrderId(order.getId());
        invoice.setIssuedAt(now);
        long dueDays = switch (order.getPaymentMethod()) {
            case CARD -> 0;
            case BANK_TRANSFER -> props.getBankTransferDueDays();
            case ACCOUNT -> company.getPaymentTermDays() == null ? 30 : company.getPaymentTermDays();
        };
        invoice.setDueAt(now.plus(dueDays, ChronoUnit.DAYS));
        invoice.setPaymentMethod(order.getPaymentMethod());
        invoice.setCurrency(order.getCurrency());
        invoice.setSubtotal(order.getSubtotal());
        invoice.setShipping(order.getShipping());
        invoice.setVatRate(order.getVatRate());
        invoice.setVat(order.getVat());
        invoice.setTotal(order.getTotal());
        invoice.setAmountPaid(Money.ZERO);
        invoice.setStatus(DistributorInvoice.Status.OPEN);
        DistributorInvoice saved = invoices.save(invoice);
        audit.success("DISTRIBUTOR_INVOICE_ISSUE", DistributorAudit.INVOICE, saved.getId(),
                "order", order.getNumber(), "total", saved.getTotal());
        return saved;
    }

    /** Voids an order's invoice (the order was cancelled). Payments already made stay on record. */
    public void voidFor(DistributorOrder order, Instant now) {
        invoices.findByOrderId(order.getId()).ifPresent(invoice -> {
            if (invoice.getStatus() == DistributorInvoice.Status.VOID) return;
            invoice.setStatus(DistributorInvoice.Status.VOID);
            invoice.setVoidedAt(now);
            invoices.save(invoice);
            audit.success("DISTRIBUTOR_INVOICE_VOID", DistributorAudit.INVOICE, invoice.getId(),
                    "order", order.getNumber(), "paid", invoice.getAmountPaid());
        });
    }

    // ── recording money ──────────────────────────────────────────────────────────

    /**
     * Applies {@code amount} to {@code targets}, oldest due first, capped at each balance. Invoices this
     * source already paid are skipped, so a retried webhook or a double click records nothing twice.
     */
    public Recorded record(List<DistributorInvoice> targets, BigDecimal amount, PaymentSource source) {
        List<DistributorInvoice> open = new ArrayList<>();
        for (DistributorInvoice invoice : targets) {
            boolean alreadyPaidBySource = source.transferId() != null
                    ? payments.existsByInvoiceIdAndTransferId(invoice.getId(), source.transferId())
                    : source.creditNoteId() != null
                    ? payments.existsByInvoiceIdAndCreditNoteId(invoice.getId(), source.creditNoteId())
                    : source.stripePaymentIntentId() != null
                      && payments.existsByInvoiceIdAndStripePaymentIntentId(invoice.getId(), source.stripePaymentIntentId());
            if (!alreadyPaidBySource) open.add(invoice);
        }
        PaymentAllocator.Allocation allocation = PaymentAllocator.allocate(open, amount);
        List<DistributorInvoice> paidInFull = new ArrayList<>();
        for (PaymentAllocator.Applied applied : allocation.applied()) {
            if (applied.amount().signum() <= 0) continue;
            DistributorInvoice invoice = applied.invoice();
            DistributorInvoicePayment payment = new DistributorInvoicePayment();
            payment.setInvoiceId(invoice.getId());
            payment.setCompanyId(invoice.getCompanyId());
            payment.setPaidAt(source.at());
            payment.setAmount(applied.amount());
            payment.setMethod(source.method());
            payment.setReference(cut(source.reference(), 140));
            payment.setTransferId(source.transferId());
            payment.setStripePaymentIntentId(source.stripePaymentIntentId());
            payment.setCreditNoteId(source.creditNoteId());
            payment.setCardBrand(cut(source.cardBrand(), 30));
            payment.setCardLast4(cut(source.cardLast4(), 4));
            payments.save(payment);

            invoice.setAmountPaid(Money.of(invoice.getAmountPaid()).add(applied.amount()));
            if (invoice.balance().signum() <= 0) {
                invoice.setStatus(DistributorInvoice.Status.PAID);
                invoice.setPaidAt(source.at());
                paidInFull.add(invoice);
            }
            invoices.save(invoice);
            audit.success("DISTRIBUTOR_INVOICE_PAYMENT", DistributorAudit.INVOICE, invoice.getId(),
                    "method", source.method().api(), "amount", applied.amount(), "balance", invoice.balance());
        }
        return new Recorded(allocation, paidInFull);
    }

    // ── credit ───────────────────────────────────────────────────────────────────

    /** Used credit = what is still owed on open on-account invoices. */
    public CreditState creditState(DistributorCompany company, Instant now) {
        List<DistributorInvoice> onAccount = invoices.findByCompanyIdAndStatusAndPaymentMethod(company.getId(),
                DistributorInvoice.Status.OPEN, DistributorPaymentMethod.ACCOUNT);
        BigDecimal used = onAccount.stream().map(DistributorInvoice::balance).reduce(Money.ZERO, BigDecimal::add);
        long maxOverdue = invoices.findByCompanyIdAndStatus(company.getId(), DistributorInvoice.Status.OPEN).stream()
                .filter(invoice -> invoice.balance().signum() > 0)
                .mapToLong(invoice -> daysOverdue(invoice, now)).max().orElse(0);
        BigDecimal limit = Money.of(company.getCreditLimit());
        return new CreditState(limit, Money.of(used), Money.max(Money.ZERO, limit.subtract(used)), Math.max(0, maxOverdue),
                company.getPaymentTermDays() == null ? 30 : company.getPaymentTermDays());
    }

    /** Why an order of {@code total} cannot go on account, or null when it can. */
    public String accountBlock(DistributorCompany company, BigDecimal total, Instant now) {
        CreditState state = creditState(company, now);
        if (state.maxDaysOverdue() > MAX_DAYS_OVERDUE_FOR_ACCOUNT) return "account_overdue";
        if (state.available().compareTo(Money.of(total)) < 0) return "account_limit";
        return null;
    }

    @Transactional(readOnly = true)
    public CreditSummaryView creditSummary(DistributorCompany company) {
        Instant now = Instant.now();
        CreditState state = creditState(company, now);
        List<DistributorInvoice> open = invoices.findByCompanyIdAndStatusAndPaymentMethod(company.getId(),
                        DistributorInvoice.Status.OPEN, DistributorPaymentMethod.ACCOUNT).stream()
                .filter(invoice -> invoice.balance().signum() > 0)
                .sorted(Comparator.comparing(DistributorInvoice::getDueAt)).toList();
        List<InvoiceView> openViews = views(open);
        List<InvoiceView> overdue = openViews.stream()
                .filter(view -> daysOverdue(view.dueAt(), now) > 0).toList();
        BigDecimal utilisation = state.limit().signum() > 0
                ? state.used().divide(state.limit(), 4, RoundingMode.HALF_UP).min(BigDecimal.ONE)
                : BigDecimal.ONE;
        long maxOverdue = open.stream().mapToLong(invoice -> daysOverdue(invoice, now)).max().orElse(0);
        return new CreditSummaryView(state.termDays(), state.limit(), state.used(), state.available(), utilisation,
                openViews, overdue, Math.max(0, maxOverdue));
    }

    // ── reads ────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<InvoiceView> list(UUID companyId, String status) {
        Instant now = Instant.now();
        List<DistributorInvoice> all = invoices.findByCompanyIdOrderByIssuedAtDesc(companyId);
        List<DistributorInvoice> filtered = switch (status == null ? "" : status.trim().toLowerCase()) {
            case "" -> all;
            case "open" -> all.stream().filter(i -> i.getStatus() == DistributorInvoice.Status.OPEN).toList();
            case "paid" -> all.stream().filter(i -> i.getStatus() == DistributorInvoice.Status.PAID).toList();
            case "void" -> all.stream().filter(i -> i.getStatus() == DistributorInvoice.Status.VOID).toList();
            case "overdue" -> all.stream().filter(i -> i.balance().signum() > 0 && daysOverdue(i, now) > 0).toList();
            default -> throw DistributorException.invalid("status", "status must be open, paid, void or overdue");
        };
        return views(filtered);
    }

    @Transactional(readOnly = true)
    public InvoiceView get(UUID companyId, String idOrNumber) {
        return views(List.of(find(companyId, idOrNumber))).get(0);
    }

    public DistributorInvoice find(UUID companyId, String idOrNumber) {
        UUID uuid = parseUuid(idOrNumber);
        return (uuid != null ? invoices.findByIdAndCompanyId(uuid, companyId)
                : invoices.findByNumberAndCompanyId(idOrNumber, companyId))
                .orElseThrow(DistributorException::notFound);
    }

    /** Invoices of one company named by number or UUID; any that is not the company's is "not found". */
    public List<DistributorInvoice> findAll(UUID companyId, Collection<String> idsOrNumbers) {
        Set<String> numbersWanted = new HashSet<>();
        Set<UUID> uuids = new HashSet<>();
        for (String value : idsOrNumbers) {
            if (value == null || value.isBlank()) continue;
            UUID uuid = parseUuid(value.trim());
            if (uuid != null) uuids.add(uuid); else numbersWanted.add(value.trim());
        }
        List<DistributorInvoice> found = new ArrayList<>();
        if (!numbersWanted.isEmpty()) found.addAll(invoices.findByCompanyIdAndNumberIn(companyId, numbersWanted));
        if (!uuids.isEmpty()) found.addAll(invoices.findByCompanyIdAndIdIn(companyId, uuids));
        Map<UUID, DistributorInvoice> distinct = found.stream()
                .collect(Collectors.toMap(DistributorInvoice::getId, Function.identity(), (a, b) -> a, java.util.LinkedHashMap::new));
        if (distinct.size() != numbersWanted.size() + uuids.size()) {
            throw DistributorException.notFound("not_found", "An invoice was not found");
        }
        return new ArrayList<>(distinct.values());
    }

    @Transactional(readOnly = true)
    public StatementView statement(UUID companyId, LocalDate from, LocalDate to) {
        Instant now = Instant.now();
        Instant start = from.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant end = to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        List<DistributorInvoice> all = invoices.findByCompanyIdOrderByIssuedAtDesc(companyId).stream()
                .filter(i -> i.getStatus() != DistributorInvoice.Status.VOID).toList();
        Map<UUID, DistributorInvoice> byId = all.stream().collect(Collectors.toMap(DistributorInvoice::getId, Function.identity()));
        List<DistributorInvoicePayment> paid = all.isEmpty() ? List.of()
                : payments.findByInvoiceIdInOrderByPaidAtAsc(byId.keySet());

        record Row(Instant date, String type, String reference, String relatedTo, String method, BigDecimal debit, BigDecimal credit) {}
        List<Row> rows = new ArrayList<>();
        for (DistributorInvoice invoice : all) {
            rows.add(new Row(invoice.getIssuedAt(), "invoice", invoice.getNumber(), null, null, Money.of(invoice.getTotal()), Money.ZERO));
        }
        for (DistributorInvoicePayment payment : paid) {
            // A credit note is on the statement once, when it is issued (below); applying it to an invoice only
            // moves that credit, so listing the application too would count it twice.
            if (payment.getMethod() == DistributorInvoicePayment.Method.CREDIT_NOTE) continue;
            rows.add(new Row(payment.getPaidAt(), "payment", payment.getReference(), byId.get(payment.getInvoiceId()).getNumber(),
                    payment.getMethod().api(), Money.ZERO, Money.of(payment.getAmount())));
        }
        List<DistributorCreditNote> notes = creditNotes.findByCompanyIdOrderByIssuedAtDesc(companyId);
        for (DistributorCreditNote note : notes) {
            rows.add(new Row(note.getIssuedAt(), "credit_note", note.getNumber(), note.displayRef(), note.getSource().api(),
                    Money.ZERO, Money.of(note.getAmount())));
        }
        BigDecimal availableCredit = notes.stream().map(DistributorCreditNote::remaining).reduce(Money.ZERO, BigDecimal::add);
        rows.sort(Comparator.comparing(Row::date));

        BigDecimal opening = rows.stream().filter(r -> r.date().isBefore(start))
                .map(r -> r.debit().subtract(r.credit())).reduce(Money.ZERO, BigDecimal::add);
        BigDecimal balance = opening;
        List<StatementEntryView> entries = new ArrayList<>();
        for (Row row : rows) {
            if (row.date().isBefore(start) || !row.date().isBefore(end)) continue;
            balance = balance.add(row.debit()).subtract(row.credit());
            entries.add(new StatementEntryView(row.date(), row.type(), row.reference(), row.relatedTo(), row.method(),
                    row.debit(), row.credit(), balance));
        }

        BigDecimal current = Money.ZERO, d30 = Money.ZERO, d60 = Money.ZERO, older = Money.ZERO;
        for (DistributorInvoice invoice : all) {
            BigDecimal due = invoice.balance();
            if (due.signum() <= 0) continue;
            long late = daysOverdue(invoice, now);
            if (late <= 0) current = current.add(due);
            else if (late <= 30) d30 = d30.add(due);
            else if (late <= 60) d60 = d60.add(due);
            else older = older.add(due);
        }
        BigDecimal totalDue = current.add(d30).add(d60).add(older);
        return new StatementView(from.toString(), to.toString(), Money.of(opening), entries, Money.of(balance),
                new AgingView(current, d30, d60, older), Money.of(totalDue), Money.of(availableCredit));
    }

    // ── views ────────────────────────────────────────────────────────────────────

    public List<InvoiceView> views(List<DistributorInvoice> list) {
        if (list.isEmpty()) return List.of();
        List<UUID> orderIds = list.stream().map(DistributorInvoice::getOrderId).distinct().toList();
        Map<UUID, DistributorOrder> ordersById = orders.findByIdIn(orderIds).stream()
                .collect(Collectors.toMap(DistributorOrder::getId, Function.identity()));
        Map<UUID, List<DistributorOrderLine>> linesByOrder = orderLines.findByOrderIdInOrderByPositionAsc(orderIds).stream()
                .collect(Collectors.groupingBy(DistributorOrderLine::getOrderId));
        Map<UUID, List<DistributorInvoicePayment>> paymentsByInvoice = payments
                .findByInvoiceIdInOrderByPaidAtAsc(list.stream().map(DistributorInvoice::getId).toList()).stream()
                .collect(Collectors.groupingBy(DistributorInvoicePayment::getInvoiceId));
        Set<UUID> transferIds = paymentsByInvoice.values().stream().flatMap(List::stream)
                .map(DistributorInvoicePayment::getTransferId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<UUID, String> transferNumbers = transferIds.isEmpty() ? Map.of() : transfers.findByIdIn(transferIds).stream()
                .collect(Collectors.toMap(DistributorBankTransfer::getId, DistributorBankTransfer::getNumber));
        List<InvoiceView> out = new ArrayList<>();
        for (DistributorInvoice invoice : list) {
            DistributorOrder order = ordersById.get(invoice.getOrderId());
            out.add(view(invoice, order, linesByOrder.getOrDefault(invoice.getOrderId(), List.of()),
                    paymentsByInvoice.getOrDefault(invoice.getId(), List.of()), transferNumbers));
        }
        return out;
    }

    static InvoiceView view(DistributorInvoice invoice, DistributorOrder order, List<DistributorOrderLine> lines,
                            List<DistributorInvoicePayment> paid, Map<UUID, String> transferNumbers) {
        BillToView billTo = order == null ? null : new BillToView(order.getCustomerCompanyName(), order.getCustomerTaxId(),
                new AddressView(order.getBillLine1(), order.getBillLine2(), order.getBillCity(), order.getBillRegion(),
                        order.getBillPostalCode(), order.getBillCountry()));
        List<InvoiceLineView> lineViews = lines.stream().map(line -> new InvoiceLineView(line.getSku(), line.getName(),
                line.getQuantity(), line.getUnitPrice(), line.getLineTotal())).toList();
        List<InvoicePaymentView> paymentViews = paid.stream().map(p -> new InvoicePaymentView(p.getId(), p.getPaidAt(),
                p.getAmount(), p.getMethod().api(), p.getReference(),
                p.getCardLast4() == null ? null : new CardView(p.getCardBrand(), p.getCardLast4()),
                p.getTransferId() == null ? null : transferNumbers.get(p.getTransferId()))).toList();
        return new InvoiceView(invoice.getNumber(), invoice.getId(), order == null ? null : order.getNumber(),
                invoice.getIssuedAt(), invoice.getDueAt(), invoice.getPaymentMethod().api(), invoice.getCurrency(), billTo,
                lineViews, new TotalsView(invoice.getSubtotal(), invoice.getShipping(), Money.fraction(invoice.getVatRate()),
                invoice.getVat(), invoice.getTotal()), paymentViews, invoice.getStatus().api(),
                Money.of(invoice.getAmountPaid()), invoice.balance());
    }

    public static long daysOverdue(DistributorInvoice invoice, Instant now) {
        return daysOverdue(invoice.getDueAt(), now);
    }

    static long daysOverdue(Instant dueAt, Instant now) {
        return ChronoUnit.DAYS.between(dueAt.atOffset(ZoneOffset.UTC).toLocalDate(), now.atOffset(ZoneOffset.UTC).toLocalDate());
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
