package com.buyology.ecommerce.distributor.mdf;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.AdminRequestView;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.BalanceView;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.ClaimDecisionInput;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.ClaimInput;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.ClaimView;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.DecisionInput;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.DetailView;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.EventView;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.FileRef;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.OverviewView;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.RequestInput;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.RequestView;
import com.buyology.ecommerce.distributor.mdf.MdfRequest.ActivityType;
import com.buyology.ecommerce.distributor.mdf.MdfRequest.Status;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
import com.buyology.ecommerce.distributor.programme.ProgrammeAdminGuards;
import com.buyology.ecommerce.distributor.programme.ProgrammeCalendar;
import com.buyology.ecommerce.distributor.programme.ProgrammeCompanies;
import com.buyology.ecommerce.distributor.programme.ProgrammeInput;
import com.buyology.ecommerce.distributor.programme.ProgrammeLock;
import com.buyology.ecommerce.distributor.programme.ProgrammeMailer;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties;
import com.buyology.ecommerce.distributor.programme.StaffCaller;
import com.buyology.ecommerce.distributor.programme.credit.ProgrammeCreditNotes;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFile;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFileService;
import com.buyology.ecommerce.distributor.programme.notice.ProgrammeNotices;
import com.buyology.ecommerce.distributor.target.TargetService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Marketing development funds (the dashboard's {@code mdf/index.ts}): the fund accrues on the calendar year's
 * purchases and expires at the year's end; the distributor asks for pre-approval, runs the activity, then claims
 * with 1–5 proofs; Dithari pays approved claims as credit notes.
 */
@Service
public class MdfService {

    public static final String PREFIX = "MDF";
    private static final Set<Role> NETWORK = Set.of(Role.OWNER, Role.BUYER);

    private final MdfRequestRepository requests;
    private final MdfEventRepository events;
    private final TargetService targets;
    private final ProgrammeFileService files;
    private final ProgrammeCreditNotes creditNotes;
    private final ProgrammeCompanies companies;
    private final ProgrammeLock lock;
    private final DocumentNumbers numbers;
    private final ProgrammeProperties props;
    private final DistributorProperties distributorProps;
    private final ProgrammeMailer mailer;
    private final ProgrammeNotices notices;
    private final DistributorAudit audit;
    private final StaffCaller staff;
    private final Clock clock;

    @Autowired
    public MdfService(MdfRequestRepository requests, MdfEventRepository events, TargetService targets, ProgrammeFileService files,
                      ProgrammeCreditNotes creditNotes, ProgrammeCompanies companies, ProgrammeLock lock, DocumentNumbers numbers,
                      ProgrammeProperties props, DistributorProperties distributorProps, ProgrammeMailer mailer,
                      ProgrammeNotices notices, DistributorAudit audit, StaffCaller staff) {
        this(requests, events, targets, files, creditNotes, companies, lock, numbers, props, distributorProps, mailer, notices,
                audit, staff, Clock.systemUTC());
    }

    MdfService(MdfRequestRepository requests, MdfEventRepository events, TargetService targets, ProgrammeFileService files,
               ProgrammeCreditNotes creditNotes, ProgrammeCompanies companies, ProgrammeLock lock, DocumentNumbers numbers,
               ProgrammeProperties props, DistributorProperties distributorProps, ProgrammeMailer mailer,
               ProgrammeNotices notices, DistributorAudit audit, StaffCaller staff, Clock clock) {
        this.requests = requests;
        this.events = events;
        this.targets = targets;
        this.files = files;
        this.creditNotes = creditNotes;
        this.companies = companies;
        this.lock = lock;
        this.numbers = numbers;
        this.props = props;
        this.distributorProps = distributorProps;
        this.mailer = mailer;
        this.notices = notices;
        this.audit = audit;
        this.staff = staff;
        this.clock = clock;
    }

    // ── balance ──────────────────────────────────────────────────────────────────

    /** The share of the fund a request holds until it is paid or released. */
    static BigDecimal reservedBy(MdfRequest request) {
        return switch (request.getStatus()) {
            case SUBMITTED -> Money.of(request.getAmount());
            case PRE_APPROVED, CLAIM_SUBMITTED -> Money.of(request.getApprovedAmount() != null ? request.getApprovedAmount() : request.getAmount());
            default -> Money.ZERO;
        };
    }

    /** This year's fund for the company, from its requests and the year's purchases. */
    static BalanceView balance(int year, BigDecimal purchases, BigDecimal accrualPercent, Collection<MdfRequest> all, LocalDate today) {
        BigDecimal accrued = Money.percentOf(purchases, accrualPercent);
        BigDecimal committed = Money.ZERO;
        BigDecimal claimed = Money.ZERO;
        for (MdfRequest request : all) {
            if (request.getFundYear() != year) continue;
            committed = committed.add(reservedBy(request));
            if (request.getStatus() == Status.CLAIM_APPROVED && request.getClaimActualAmount() != null) {
                claimed = claimed.add(request.getClaimActualAmount());
            }
        }
        BigDecimal available = Money.max(accrued.subtract(committed).subtract(claimed), Money.ZERO);
        LocalDate expires = LocalDate.of(year, 12, 31);
        return new BalanceView(year, ProgrammeInput.plain(accrualPercent), Money.of(purchases), accrued, Money.of(committed),
                Money.of(claimed), Money.of(available), expires, ProgrammeCalendar.daysBetween(today, expires));
    }

    @Transactional(readOnly = true)
    public BalanceView balance(UUID companyId) {
        return balance(companyId, requests.findByCompanyIdOrderByCreatedAtDesc(companyId));
    }

    private BalanceView balance(UUID companyId, List<MdfRequest> all) {
        LocalDate today = ProgrammeCalendar.today(clock);
        int year = today.getYear();
        return balance(year, targets.yearPurchases(companyId, year, today), props.getMdfAccrualPercent(), all, today);
    }

    // ── distributor ──────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public OverviewView overview(UUID companyId) {
        List<MdfRequest> all = requests.findByCompanyIdOrderByCreatedAtDesc(companyId);
        return new OverviewView(balance(companyId, all), views(all));
    }

    @Transactional(readOnly = true)
    public DetailView get(UUID companyId, String id) {
        MdfRequest request = own(companyId, id);
        return new DetailView(views(List.of(request)).get(0), balance(companyId),
                creditNotes.onAccount(companyId, request.getCreditNoteNumber()));
    }

    /** Creates or updates a draft; with {@code submit}, sends it for pre-approval against the available fund. */
    @Transactional
    public RequestView save(DistributorPrincipal me, String id, RequestInput input) {
        if (input == null) throw DistributorException.invalid("title", "Fill in the request");
        ActivityType type = activityType(input.activityType());
        String title = ProgrammeInput.text(input.title(), 3, 100, "title");
        LocalDate planned = ProgrammeInput.date(input.plannedDate(), "plannedDate");
        BigDecimal amount = ProgrammeInput.money(input.amount(), "amount");
        String description = ProgrammeInput.text(input.description(), 10, 2000, "description");
        boolean submit = Boolean.TRUE.equals(input.submit());

        MdfRequest request = id == null ? null : own(me.companyId(), id);
        if (request != null && request.getStatus() != Status.DRAFT) {
            throw DistributorException.conflict("mdf_not_editable", "Only a draft can be changed");
        }
        LocalDate today = ProgrammeCalendar.today(clock);
        Instant now = clock.instant();
        if (submit) {
            // One submission at a time per company, so two requests cannot both spend the same available fund.
            lock.acquire(ProgrammeLock.MDF, me.companyId());
            BalanceView balance = balance(me.companyId());
            if (planned.isBefore(today)) throw DistributorException.conflict("mdf_date_past", "The activity date has passed");
            if (planned.isAfter(balance.expiresOn())) {
                throw DistributorException.conflict("mdf_date_after_expiry", "The activity must take place before this year's fund expires");
            }
            if (amount.compareTo(balance.available()) > 0) {
                throw DistributorException.conflict("mdf_over_available", "The amount is more than the fund available")
                        .with("available", balance.available());
            }
        }
        if (request == null) {
            request = new MdfRequest();
            request.setNumber(numbers.next(PREFIX));
            request.setCompanyId(me.companyId());
            request.setFundYear(today.getYear());
            request.setCreatedByMemberId(me.memberId());
            request.setCreatedByName(me.name());
            request.setCreatedAt(now);
        }
        request.setActivityType(type);
        request.setTitle(title);
        request.setPlannedDate(planned);
        request.setAmount(amount);
        request.setDescription(description);
        boolean created = request.getId() == null;
        request.setStatus(submit ? Status.SUBMITTED : Status.DRAFT);
        MdfRequest saved = requests.saveAndFlush(request);
        if (created || submit) events.save(new MdfEvent(saved.getId(), saved.getStatus().api(), now, me.name(), null));
        audit.success(submit ? "DISTRIBUTOR_MDF_SUBMIT" : "DISTRIBUTOR_MDF_DRAFT", "DistributorMdfRequest", saved.getNumber(),
                "companyId", me.companyId(), "amount", amount);
        if (submit) {
            mailer.staffMdfSubmitted(companies.get(me.companyId()).getName(), saved.getNumber(), saved.getTitle(), amount,
                    distributorProps.getCurrency(), false);
        }
        return views(List.of(saved)).get(0);
    }

    @Transactional
    public void deleteDraft(DistributorPrincipal me, String id) {
        MdfRequest request = own(me.companyId(), id);
        if (request.getStatus() != Status.DRAFT) throw DistributorException.conflict("mdf_not_editable", "Only a draft can be deleted");
        requests.delete(request);
        audit.success("DISTRIBUTOR_MDF_DELETE", "DistributorMdfRequest", request.getNumber(), "companyId", me.companyId());
    }

    @Transactional
    public RequestView claim(DistributorPrincipal me, String id, ClaimInput input) {
        if (input == null) throw DistributorException.invalid("actualAmount", "Fill in the claim");
        BigDecimal actual = ProgrammeInput.money(input.actualAmount(), "actualAmount");
        String results = ProgrammeInput.text(input.results(), 10, 2000, "results");
        List<UUID> proofIds = new ArrayList<>();
        if (input.proofs() != null) {
            for (FileRef ref : input.proofs()) {
                if (ref == null || ref.id() == null) throw DistributorException.badRequest("file_invalid", "A proof is missing its file");
                proofIds.add(ref.id());
            }
        }
        if (proofIds.isEmpty()) throw DistributorException.badRequest("proof_required", "Attach at least one proof");
        if (proofIds.size() > ProgrammeProperties.MDF_MAX_PROOFS) {
            throw DistributorException.badRequest("proof_too_many", "Attach at most " + ProgrammeProperties.MDF_MAX_PROOFS + " proofs");
        }
        MdfRequest request = own(me.companyId(), id);
        if (request.getStatus() != Status.PRE_APPROVED) throw DistributorException.conflict("final_status", "Only a pre-approved request can be claimed");
        if (request.getPlannedDate().isAfter(ProgrammeCalendar.today(clock))) {
            throw DistributorException.conflict("mdf_claim_too_early", "Claim after the activity has taken place");
        }
        BigDecimal approved = request.getApprovedAmount() != null ? request.getApprovedAmount() : request.getAmount();
        if (actual.compareTo(approved) > 0) {
            throw DistributorException.conflict("mdf_over_approved", "The claim is more than the approved amount").with("approved", Money.of(approved));
        }
        files.attach(me.companyId(), proofIds, ProgrammeFile.Purpose.MDF_PROOF, ProgrammeFile.OWNER_MDF_CLAIM, request.getId());
        Instant now = clock.instant();
        request.setStatus(Status.CLAIM_SUBMITTED);
        request.setClaimSubmittedAt(now);
        request.setClaimSubmittedBy(me.name());
        request.setClaimActualAmount(actual);
        request.setClaimResults(results);
        requests.save(request);
        events.save(new MdfEvent(request.getId(), "claim_submitted", now, me.name(), null));
        audit.success("DISTRIBUTOR_MDF_CLAIM", "DistributorMdfRequest", request.getNumber(), "amount", actual, "proofs", proofIds.size());
        mailer.staffMdfSubmitted(companies.get(me.companyId()).getName(), request.getNumber(), request.getTitle(), actual,
                distributorProps.getCurrency(), true);
        return views(List.of(request)).get(0);
    }

    @Transactional(readOnly = true)
    public SignedUrlView proofUrl(UUID companyId, String id, UUID fileId) {
        MdfRequest request = own(companyId, id);
        return files.url(companyId, fileId, ProgrammeFile.OWNER_MDF_CLAIM, List.of(request.getId()));
    }

    // ── Dithari ──────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AdminRequestView> adminList(UUID companyId, String status) {
        Status wanted = status(status);
        if (wanted == Status.DRAFT) return List.of();
        List<MdfRequest> found = requests.findForAdmin(Status.DRAFT, companyId, wanted);
        found = found.subList(0, Math.min(found.size(), 500));
        return adminViews(found);
    }

    @Transactional(readOnly = true)
    public AdminRequestView adminGet(String id) {
        return adminViews(List.of(visibleToStaff(id))).get(0);
    }

    /** Pre-approves (optionally for less than asked) or declines a submitted request. */
    @Transactional
    public AdminRequestView decide(String id, DecisionInput input) {
        String decision = input == null || input.decision() == null ? "" : input.decision().trim().toLowerCase(Locale.ROOT);
        if (!decision.equals("pre_approved") && !decision.equals("declined")) {
            throw DistributorException.invalid("decision", "Choose pre_approved or declined");
        }
        String comment = ProgrammeInput.optional(input.comment(), 1000, "comment");
        if (decision.equals("declined") && comment == null) throw DistributorException.badRequest("reason_required", "Say why it is declined");
        MdfRequest request = visibleToStaff(id);
        if (request.getStatus() != Status.SUBMITTED) throw DistributorException.conflict("final_status", "Only a submitted request can be decided");
        BigDecimal approved = null;
        if (decision.equals("pre_approved")) {
            approved = input.approvedAmount() == null ? Money.of(request.getAmount()) : ProgrammeInput.money(input.approvedAmount(), "approvedAmount");
            if (approved.compareTo(request.getAmount()) > 0) throw DistributorException.invalid("approvedAmount", "Approve at most the amount asked for");
        }
        Instant now = clock.instant();
        request.setStatus(decision.equals("pre_approved") ? Status.PRE_APPROVED : Status.DECLINED);
        request.setApprovedAmount(approved);
        request.setDecisionComment(comment);
        request.setDecidedAt(now);
        requests.save(request);
        events.save(new MdfEvent(request.getId(), request.getStatus().api(), now, StaffCaller.DITHARI_LOWER, comment));
        audit.success("DISTRIBUTOR_MDF_DECIDE", "DistributorMdfRequest", request.getNumber(), "decision", decision, "approved", approved);
        mailer.mdfDecided(request.getCompanyId(), request.getCreatedByMemberId(), request.getNumber(), request.getTitle(),
                request.getStatus().api(), comment, approved, distributorProps.getCurrency(), null);
        notices.publish(request.getCompanyId(), NETWORK, memberIds(request), "mdf_request_decided",
                ProgrammeNotices.params("requestId", request.getNumber(), "title", request.getTitle(), "status", request.getStatus().api()),
                "/mdf/" + request.getNumber());
        return adminGet(request.getNumber());
    }

    /** Pays a claim as a credit note (needs distributor:payments), or rejects it with a reason. */
    @Transactional
    public AdminRequestView decideClaim(String id, ClaimDecisionInput input) {
        String decision = input == null || input.decision() == null ? "" : input.decision().trim().toLowerCase(Locale.ROOT);
        if (!decision.equals("approved") && !decision.equals("rejected")) {
            throw DistributorException.invalid("decision", "Choose approved or rejected");
        }
        String reason = ProgrammeInput.optional(input.reason(), 1000, "reason");
        if (decision.equals("rejected") && reason == null) throw DistributorException.badRequest("reason_required", "Say why the claim is rejected");
        if (decision.equals("approved") && !staff.has(ProgrammeAdminGuards.PAYMENTS)) {
            // Approving pays money out; it takes the same permission as approving a bank transfer.
            throw DistributorException.forbidden();
        }
        if (decision.equals("rejected") && !staff.has(ProgrammeAdminGuards.PROGRAMME)) {
            // Rejecting is a programme decision (API-B section 5): distributor:payments alone may only pay.
            throw DistributorException.forbidden();
        }
        MdfRequest request = visibleToStaff(id);
        if (request.getStatus() != Status.CLAIM_SUBMITTED) throw DistributorException.conflict("final_status", "Only a submitted claim can be decided");
        Instant now = clock.instant();
        String creditNote = null;
        if (decision.equals("approved")) {
            lock.acquire(ProgrammeLock.MDF, request.getCompanyId());
            ProgrammeCreditNotes.Issued note = creditNotes.issue(new ProgrammeCreditNotes.Issue(request.getCompanyId(),
                    ProgrammeCreditNotes.Source.MDF, request.getNumber(), request.getClaimActualAmount(),
                    distributorProps.getCurrency(), "Marketing funds: " + request.getTitle(), staff.userId(), staff.displayName()));
            creditNote = note.number();
            request.setStatus(Status.CLAIM_APPROVED);
            request.setCreditNoteNumber(creditNote);
        } else {
            request.setStatus(Status.CLAIM_REJECTED);
            request.setClaimRejectionReason(reason);
        }
        request.setClaimDecidedAt(now);
        requests.save(request);
        events.save(new MdfEvent(request.getId(), request.getStatus().api(), now, StaffCaller.DITHARI_LOWER, reason));
        audit.success("DISTRIBUTOR_MDF_CLAIM_DECIDE", "DistributorMdfRequest", request.getNumber(), "decision", decision,
                "amount", request.getClaimActualAmount(), "creditNote", creditNote);
        mailer.mdfDecided(request.getCompanyId(), request.getCreatedByMemberId(), request.getNumber(), request.getTitle(),
                request.getStatus().api(), reason, request.getClaimActualAmount(), distributorProps.getCurrency(), creditNote);
        notices.publish(request.getCompanyId(), NETWORK, memberIds(request), "mdf_claim_decided",
                ProgrammeNotices.params("requestId", request.getNumber(), "title", request.getTitle(), "status", request.getStatus().api(),
                        "amount", formatMoney(request.getClaimActualAmount())), "/mdf/" + request.getNumber());
        return adminGet(request.getNumber());
    }

    @Transactional(readOnly = true)
    public SignedUrlView adminProofUrl(String id, UUID fileId) {
        MdfRequest request = visibleToStaff(id);
        return files.url(request.getCompanyId(), fileId, ProgrammeFile.OWNER_MDF_CLAIM, List.of(request.getId()));
    }

    // ── helpers ──────────────────────────────────────────────────────────────────

    private static ActivityType activityType(String value) {
        try {
            return ActivityType.valueOf(value == null ? "" : value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw DistributorException.invalid("activityType", "Choose the kind of activity");
        }
    }

    private static Status status(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Status.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw DistributorException.invalid("status", "Unknown status");
        }
    }

    private MdfRequest find(String id) {
        if (id == null || id.isBlank()) return null;
        UUID uuid = ProgrammeInput.uuid(id);
        if (uuid != null) return requests.findById(uuid).orElse(null);
        return requests.findByNumber(id.trim().toUpperCase(Locale.ROOT)).orElse(null);
    }

    private MdfRequest own(UUID companyId, String id) {
        MdfRequest request = find(id);
        if (request == null || !request.getCompanyId().equals(companyId)) throw DistributorException.notFound();
        return request;
    }

    /** Dithari never sees a distributor's unsent drafts. */
    private MdfRequest visibleToStaff(String id) {
        MdfRequest request = find(id);
        if (request == null || request.getStatus() == Status.DRAFT) throw DistributorException.notFound();
        return request;
    }

    private static Set<UUID> memberIds(MdfRequest request) {
        return request.getCreatedByMemberId() == null ? Set.of() : Set.of(request.getCreatedByMemberId());
    }

    private String formatMoney(BigDecimal amount) {
        return distributorProps.getCurrency() + " " + new java.text.DecimalFormat("#,##0.00",
                java.text.DecimalFormatSymbols.getInstance(Locale.ENGLISH)).format(Money.of(amount));
    }

    private List<RequestView> views(List<MdfRequest> list) {
        if (list.isEmpty()) return List.of();
        List<UUID> ids = list.stream().map(MdfRequest::getId).toList();
        Map<UUID, List<EventView>> history = new HashMap<>();
        events.findByRequestIdInOrderByOccurredAtAsc(ids).forEach(e -> history.computeIfAbsent(e.getRequestId(), k -> new ArrayList<>())
                .add(new EventView(e.getStatus(), e.getOccurredAt(), e.getByName(), e.getNote())));
        Map<UUID, List<StoredFileView>> proofs = files.viewsByOwner(ProgrammeFile.OWNER_MDF_CLAIM, ids);
        List<RequestView> out = new ArrayList<>();
        for (MdfRequest r : list) {
            ClaimView claim = r.getClaimSubmittedAt() == null ? null : new ClaimView(r.getClaimSubmittedAt(), r.getClaimSubmittedBy(),
                    Money.of(r.getClaimActualAmount()), proofs.getOrDefault(r.getId(), List.of()), r.getClaimResults(),
                    r.getClaimDecidedAt(), r.getClaimRejectionReason(), r.getCreditNoteNumber());
            out.add(new RequestView(r.getNumber(), r.getId(), r.getFundYear(), r.getCreatedAt(), r.getCreatedByName(), r.getUpdatedAt(),
                    r.getActivityType().name().toLowerCase(Locale.ROOT), r.getTitle(), r.getPlannedDate(), Money.of(r.getAmount()),
                    r.getDescription(), r.getStatus().api(), r.getApprovedAmount() == null ? null : Money.of(r.getApprovedAmount()),
                    r.getDecisionComment(), r.getDecidedAt(), claim, history.getOrDefault(r.getId(), List.of())));
        }
        return out;
    }

    private List<AdminRequestView> adminViews(List<MdfRequest> list) {
        List<RequestView> views = views(list);
        Set<UUID> companyIds = new HashSet<>();
        list.forEach(r -> companyIds.add(r.getCompanyId()));
        Map<UUID, CompanyRef> refs = companies.refs(companyIds);
        Map<UUID, BalanceView> balances = new HashMap<>();
        List<AdminRequestView> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            UUID companyId = list.get(i).getCompanyId();
            BalanceView balance = balances.computeIfAbsent(companyId, this::balance);
            out.add(new AdminRequestView(views.get(i), refs.get(companyId), balance));
        }
        return out;
    }
}
