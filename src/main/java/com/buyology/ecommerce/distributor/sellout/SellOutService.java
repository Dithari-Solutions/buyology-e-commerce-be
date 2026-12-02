package com.buyology.ecommerce.distributor.sellout;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
import com.buyology.ecommerce.distributor.programme.ProgrammeCalendar;
import com.buyology.ecommerce.distributor.programme.ProgrammeCompanies;
import com.buyology.ecommerce.distributor.programme.ProgrammeJson;
import com.buyology.ecommerce.distributor.programme.ProgrammeMailer;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties;
import com.buyology.ecommerce.distributor.programme.SkuDirectory;
import com.buyology.ecommerce.distributor.programme.SkuDirectory.SkuFacts;
import com.buyology.ecommerce.distributor.programme.StaffCaller;
import com.buyology.ecommerce.distributor.programme.files.CsvFileInspector;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFile;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFileRepository;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFileService;
import com.buyology.ecommerce.distributor.programme.notice.ProgrammeNotices;
import com.buyology.ecommerce.distributor.reseller.DistributorReseller;
import com.buyology.ecommerce.distributor.reseller.ResellerService;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.AdminReportView;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.CommentInput;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.CsvImportView;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.CurrentSummary;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.DraftLine;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.EditorData;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.EditorReseller;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.EventView;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.LastMonthSummary;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.LineView;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.OverviewView;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.ReportInput;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.ReportView;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.SellOutSummary;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.TotalsView;
import com.buyology.ecommerce.distributor.sellout.SellOutFigures.Period;
import com.buyology.ecommerce.distributor.sellout.SellOutFigures.Pricing;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Monthly sell-out and inventory reports (the dashboard's {@code sell-out/index.ts}): draft → submitted → accepted
 * by Dithari, or needs correction → resubmitted; due on the 5th of the following month; CSV import parsed here.
 */
@Service
public class SellOutService {

    static final int MAX_HISTORY = 24;
    static final Set<Role> REPORTERS = EnumSet.of(Role.OWNER, Role.BUYER, Role.LOGISTICS);
    private static final TypeReference<List<DraftLine>> DRAFT = new TypeReference<>() {};

    private final SellOutReportRepository reports;
    private final SellOutLineRepository lines;
    private final SellOutEventRepository events;
    private final ProgrammeFileService fileService;
    private final ProgrammeFileRepository files;
    private final ResellerService resellers;
    private final SkuDirectory skus;
    private final ProgrammeCompanies companies;
    private final DistributorCompanyRepository companyRepository;
    private final ProgrammeProperties props;
    private final ProgrammeMailer mailer;
    private final ProgrammeNotices notices;
    private final DistributorAudit audit;
    private final StaffCaller staff;
    private final Clock clock;

    @Autowired
    public SellOutService(SellOutReportRepository reports, SellOutLineRepository lines, SellOutEventRepository events,
                          ProgrammeFileService fileService, ProgrammeFileRepository files, ResellerService resellers,
                          SkuDirectory skus, ProgrammeCompanies companies, DistributorCompanyRepository companyRepository,
                          ProgrammeProperties props, ProgrammeMailer mailer, ProgrammeNotices notices, DistributorAudit audit,
                          StaffCaller staff) {
        this(reports, lines, events, fileService, files, resellers, skus, companies, companyRepository, props, mailer, notices,
                audit, staff, Clock.systemUTC());
    }

    SellOutService(SellOutReportRepository reports, SellOutLineRepository lines, SellOutEventRepository events,
                   ProgrammeFileService fileService, ProgrammeFileRepository files, ResellerService resellers,
                   SkuDirectory skus, ProgrammeCompanies companies, DistributorCompanyRepository companyRepository,
                   ProgrammeProperties props, ProgrammeMailer mailer, ProgrammeNotices notices, DistributorAudit audit,
                   StaffCaller staff, Clock clock) {
        this.reports = reports;
        this.lines = lines;
        this.events = events;
        this.fileService = fileService;
        this.files = files;
        this.resellers = resellers;
        this.skus = skus;
        this.companies = companies;
        this.companyRepository = companyRepository;
        this.props = props;
        this.mailer = mailer;
        this.notices = notices;
        this.audit = audit;
        this.staff = staff;
        this.clock = clock;
    }

    // ── context ──────────────────────────────────────────────────────────────────

    /** Everything a company's report views need, loaded once per request. */
    private final class Context {
        final UUID companyId;
        final Instant now;
        final int dueDay;
        final YearMonth current;
        final Map<UUID, DistributorReseller> resellerById;
        final Map<String, SellOutReport> byPeriod = new LinkedHashMap<>();
        final Map<UUID, List<SellOutReportLine>> linesBy = new HashMap<>();
        final Map<UUID, List<SellOutEvent>> eventsBy = new HashMap<>();
        final Map<UUID, StoredFileView> uploads = new HashMap<>();
        final Pricing pricing;
        final Set<String> resellerIds = new HashSet<>();
        final Map<String, SkuFacts> skuFacts;
        final YearMonth first;

        Context(UUID companyId) {
            this.companyId = companyId;
            this.now = clock.instant();
            this.dueDay = props.safeSellOutDueDay();
            this.current = ProgrammeCalendar.currentPeriod(now, dueDay);
            this.resellerById = resellers.byId(companyId);
            resellerById.keySet().forEach(id -> resellerIds.add(id.toString()));
            List<SellOutReport> stored = reports.findByCompanyIdOrderByPeriodDesc(companyId);
            stored.forEach(r -> byPeriod.put(r.getPeriod(), r));
            if (!stored.isEmpty()) {
                List<UUID> ids = stored.stream().map(SellOutReport::getId).toList();
                lines.findByReportIdInOrderByPositionAsc(ids).forEach(l -> linesBy.computeIfAbsent(l.getReportId(), k -> new ArrayList<>()).add(l));
                events.findByReportIdInOrderByOccurredAtAsc(ids).forEach(e -> eventsBy.computeIfAbsent(e.getReportId(), k -> new ArrayList<>()).add(e));
                Set<UUID> uploadIds = new HashSet<>();
                stored.forEach(r -> { if (r.getUploadFileId() != null) uploadIds.add(r.getUploadFileId()); });
                if (!uploadIds.isEmpty()) files.findAllById(uploadIds).forEach(f -> uploads.put(f.getId(), ProgrammeFileService.view(f)));
            }
            Set<String> codes = new HashSet<>();
            linesBy.values().forEach(list -> list.forEach(l -> codes.add(l.getSku())));
            stored.forEach(r -> draftOf(r).forEach(d -> { if (d.sku() != null) codes.add(d.sku()); }));
            this.skuFacts = skus.lookup(codes);
            Map<DistributorReseller.PriceLevel, BigDecimal> discounts = resellers.discounts(companyId);
            Map<UUID, BigDecimal> discountOf = new HashMap<>();
            resellerById.values().forEach(r -> discountOf.put(r.getId(), discounts.get(r.getPriceLevel())));
            this.pricing = new Pricing(skuFacts, discountOf);
            this.first = firstPeriod(companyId, stored, current);
        }

        String canonical(String sku) {
            SkuFacts facts = skuFacts.get(sku.toLowerCase(Locale.ROOT));
            return facts == null ? null : facts.sku();
        }
    }

    /** The first period a company reports: the month it joined, not before the configured start; never after now. */
    private YearMonth firstPeriod(UUID companyId, List<SellOutReport> stored, YearMonth current) {
        YearMonth start = companyRepository.findById(companyId).map(DistributorCompany::getCreatedAt)
                .map(ProgrammeCalendar::periodOf).orElse(current);
        YearMonth configured = ProgrammeCalendar.parsePeriod(props.getSellOutFirstPeriod());
        if (configured != null && configured.isAfter(start)) start = configured;
        for (SellOutReport report : stored) {
            YearMonth p = ProgrammeCalendar.parsePeriod(report.getPeriod());
            if (p != null && p.isBefore(start)) start = p;
        }
        if (start.isAfter(current)) start = current;
        YearMonth oldest = current.minusMonths(MAX_HISTORY - 1);
        return start.isBefore(oldest) ? oldest : start;
    }

    // ── reads ────────────────────────────────────────────────────────────────────

    /** Every period from the first one to the current, newest first. */
    @Transactional(readOnly = true)
    public List<ReportView> list(UUID companyId) {
        return all(new Context(companyId));
    }

    @Transactional(readOnly = true)
    public ReportView get(UUID companyId, String period) {
        Context ctx = new Context(companyId);
        YearMonth p = period(ctx, period);
        return view(ctx, p);
    }

    @Transactional(readOnly = true)
    public OverviewView overview(UUID companyId) {
        Context ctx = new Context(companyId);
        List<ReportView> all = all(ctx);
        List<ReportView> reported = all.stream().filter(SellOutService::isReported).toList();
        List<Period> recent = periods(reported.subList(0, Math.min(6, reported.size())));
        List<Period> twelve = periods(reported.subList(0, Math.min(12, reported.size())));
        return new OverviewView(all.get(0), all,
                all.stream().filter(r -> r.overdue() || "needs_correction".equals(r.status())).toList(),
                reported.isEmpty() ? null : reported.get(0),
                SellOutFigures.months(twelve, ctx.pricing), SellOutFigures.categories(recent, ctx.pricing),
                SellOutFigures.topSkus(recent, ctx.pricing, 8));
    }

    @Transactional(readOnly = true)
    public EditorData editorData(UUID companyId) {
        List<EditorReseller> list = resellers.byId(companyId).values().stream()
                .sorted(Comparator.comparing(DistributorReseller::getCompanyName, String.CASE_INSENSITIVE_ORDER))
                .map(r -> new EditorReseller(r.getId(), r.getCompanyName(), r.getStatus().api(), r.getPriceLevel().api()))
                .toList();
        return new EditorData(skus.editorList(companyId), list);
    }

    @Transactional(readOnly = true)
    public SellOutSummary summary(UUID companyId) {
        Context ctx = new Context(companyId);
        List<ReportView> all = all(ctx);
        ReportView current = all.get(0);
        long needsAction = all.stream().skip(1).filter(r -> r.overdue() || "needs_correction".equals(r.status())).count();
        ReportView previous = all.size() > 1 ? all.get(1) : null;
        LastMonthSummary last = previous != null && !previous.lines().isEmpty() && !"draft".equals(previous.status())
                ? new LastMonthSummary(previous.period(), previous.status(), previous.totals().unitsSold(),
                previous.totals().unitsOnHand(), previous.totals().sellThrough(), previous.totals().weeksOfStock())
                : null;
        return new SellOutSummary(new CurrentSummary(current.period(), current.status(), current.dueDate(), current.overdue(),
                "/sell-out/" + current.period()), needsAction, last);
    }

    @Transactional(readOnly = true)
    public SignedUrlView uploadUrl(UUID companyId, String period) {
        SellOutReport report = reports.findByCompanyIdAndPeriod(companyId, period).orElseThrow(DistributorException::notFound);
        if (report.getUploadFileId() == null) throw DistributorException.notFound();
        return fileService.url(companyId, report.getUploadFileId(), ProgrammeFile.OWNER_SELL_OUT_REPORT, List.of(report.getId()));
    }

    // ── writes ───────────────────────────────────────────────────────────────────

    @Transactional
    public ReportView saveDraft(DistributorPrincipal me, String period, ReportInput input) {
        Context ctx = new Context(me.companyId());
        YearMonth p = editable(ctx, period);
        List<DraftLine> draft = parse(input);
        SellOutReport report = ctx.byPeriod.get(p.toString());
        if (report == null) {
            report = new SellOutReport();
            report.setCompanyId(me.companyId());
            report.setPeriod(p.toString());
            report.setStatus(SellOutReport.Status.DRAFT);
        }
        report.setDraftJson(ProgrammeJson.write(draft));
        report.setUpdatedBy(me.name());
        report = reports.saveAndFlush(report);
        linkUpload(me.companyId(), report, input.uploadId());
        reports.save(report);
        audit.success("DISTRIBUTOR_SELL_OUT_DRAFT", "DistributorSellOutReport", report.getId(), "period", p.toString(),
                "lines", draft.size());
        return get(me.companyId(), p.toString());
    }

    @Transactional
    public ReportView submit(DistributorPrincipal me, String period, ReportInput input) {
        Context ctx = new Context(me.companyId());
        YearMonth p = editable(ctx, period);
        List<DraftLine> draft = parse(input);
        SellOutLines.Check check = check(ctx, draft);
        if (check.empty()) throw DistributorException.badRequest("sell_out_empty", "Add at least one line before submitting");
        if (!check.problems().isEmpty()) {
            throw DistributorException.badRequest("sell_out_invalid", "Some lines need fixing before you can submit")
                    .with("problems", check.problems());
        }
        Instant now = ctx.now;
        SellOutReport report = ctx.byPeriod.get(p.toString());
        if (report == null) {
            report = new SellOutReport();
            report.setCompanyId(me.companyId());
            report.setPeriod(p.toString());
        }
        boolean resubmission = report.getFirstSubmittedAt() != null;
        report.setStatus(SellOutReport.Status.SUBMITTED);
        report.setDraftJson(null);
        report.setFirstSubmittedAt(resubmission ? report.getFirstSubmittedAt() : now);
        report.setSubmittedAt(now);
        report.setSubmittedBy(me.name());
        report.setDecidedAt(null);
        report.setDecidedByUserId(null);
        report.setCorrectionComment(null);
        report.setUpdatedBy(me.name());
        report = reports.saveAndFlush(report);
        lines.deleteByReport(report.getId());
        int position = 0;
        for (LineView line : check.lines()) {
            lines.save(new SellOutReportLine(report.getId(), position++, line.sku(), line.unitsSold(), line.unitsOnHand(),
                    line.resellerId()));
        }
        linkUpload(me.companyId(), report, input.uploadId());
        reports.save(report);
        events.save(new SellOutEvent(report.getId(), resubmission ? "resubmitted" : "submitted", now, me.name(), null));
        audit.success("DISTRIBUTOR_SELL_OUT_SUBMIT", "DistributorSellOutReport", report.getId(), "period", p.toString(),
                "lines", check.lines().size(), "resubmission", resubmission);
        mailer.staffSellOutSubmitted(companies.get(me.companyId()).getName(), ProgrammeCalendar.periodLabel(p), resubmission);
        return get(me.companyId(), p.toString());
    }

    /**
     * Reads a CSV for a period's editor: the bytes are checked (UTF-8 text, at most 5 MB), the rows parsed and
     * checked like the editor does, and the file kept privately so the saved report can link to it. Nothing is
     * saved to the report here. A file refused as a whole is never stored.
     */
    @Transactional
    public CsvImportView importCsv(DistributorPrincipal me, String period, MultipartFile file) {
        Context ctx = new Context(me.companyId());
        editable(ctx, period);
        if (file == null || file.isEmpty()) throw DistributorException.badRequest("document_type", "Choose a CSV file");
        if (file.getSize() > CsvFileInspector.MAX_BYTES) {
            throw DistributorException.badRequest("document_size", "A sell-out CSV must be 5 MB or smaller");
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw DistributorException.badRequest("document_type", "The file could not be read");
        }
        String text = CsvFileInspector.text(bytes);
        SellOutCsv.Result result = SellOutCsv.importCsv(text, SellOutLines.MAX_LINES, resellerFinder(ctx));
        if (!result.ok()) {
            SellOutCsv.Refused refused = result.refused();
            throw DistributorException.badRequest("csv_invalid", "The file could not be imported")
                    .with("problem", refused.problem()).with("row", refused.row()).with("missing", refused.missing());
        }
        // SKUs in the file may be outside the loaded context: look them up before checking.
        Set<String> codes = new HashSet<>();
        result.imported().lines().forEach(l -> { if (l.sku() != null && !l.sku().isBlank()) codes.add(l.sku()); });
        ctx.skuFacts.putAll(skus.lookup(codes));
        SellOutLines.Check check = SellOutLines.check(result.imported().lines(), ctx::canonical, ctx.resellerIds);
        ProgrammeFile stored = fileService.store(me.companyId(), me.memberId(), me.userId(), bytes, file.getOriginalFilename(),
                ProgrammeFile.Purpose.SELL_OUT_CSV);
        audit.success("DISTRIBUTOR_SELL_OUT_IMPORT", "DistributorProgrammeFile", stored.getId(), "period", period,
                "rows", result.imported().lines().size(), "problems", check.problems().size());
        return new CsvImportView(result.imported().lines(), result.imported().rowNumbers(), check.problems(),
                ProgrammeFileService.view(stored));
    }

    // ── Dithari's review ─────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AdminReportView> adminList(UUID companyId, String status, String period) {
        SellOutReport.Status wanted = null;
        if (status != null && !status.isBlank()) {
            try {
                wanted = SellOutReport.Status.valueOf(status.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw DistributorException.invalid("status", "Unknown status");
            }
        }
        String p = period == null || period.isBlank() ? null : period.trim();
        if (p != null && ProgrammeCalendar.parsePeriod(p) == null) throw DistributorException.invalid("period", "Use YYYY-MM");
        List<SellOutReport> found = reports.findForAdmin(companyId, wanted, p);
        Map<UUID, Context> contexts = new HashMap<>();
        Set<UUID> companyIds = new HashSet<>();
        found.forEach(r -> companyIds.add(r.getCompanyId()));
        Map<UUID, CompanyRef> refs = companies.refs(companyIds);
        List<AdminReportView> out = new ArrayList<>();
        for (SellOutReport report : found.subList(0, Math.min(found.size(), 500))) {
            Context ctx = contexts.computeIfAbsent(report.getCompanyId(), Context::new);
            YearMonth rp = ProgrammeCalendar.parsePeriod(report.getPeriod());
            if (rp == null) continue;
            out.add(adminView(ctx, rp, refs.get(report.getCompanyId())));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public AdminReportView adminGet(UUID companyId, String period) {
        Context ctx = new Context(companyId);
        YearMonth p = ProgrammeCalendar.parsePeriod(period);
        if (p == null || !ctx.byPeriod.containsKey(p.toString())) throw DistributorException.notFound();
        return adminView(ctx, p, companies.ref(companyId));
    }

    @Transactional
    public AdminReportView accept(UUID companyId, String period) {
        SellOutReport report = submitted(companyId, period);
        Instant now = clock.instant();
        report.setStatus(SellOutReport.Status.ACCEPTED);
        report.setDecidedAt(now);
        report.setDecidedByUserId(staff.userId());
        report.setCorrectionComment(null);
        reports.save(report);
        events.save(new SellOutEvent(report.getId(), "accepted", now, StaffCaller.DITHARI, null));
        audit.success("DISTRIBUTOR_SELL_OUT_ACCEPT", "DistributorSellOutReport", report.getId(), "companyId", companyId,
                "period", report.getPeriod());
        YearMonth p = ProgrammeCalendar.parsePeriod(report.getPeriod());
        String label = ProgrammeCalendar.periodLabel(p);
        mailer.sellOutAccepted(companyId, report.getPeriod(), label);
        notices.publish(companyId, REPORTERS, Set.of(), "sell_out_accepted", ProgrammeNotices.params("period", label),
                "/sell-out/" + report.getPeriod());
        return adminGet(companyId, report.getPeriod());
    }

    @Transactional
    public AdminReportView requestCorrection(UUID companyId, String period, CommentInput input) {
        String comment = input == null || input.comment() == null ? "" : input.comment().trim();
        if (comment.length() < 5 || comment.length() > 1000) {
            throw DistributorException.badRequest("comment_required", "Tell the distributor what to correct (5 to 1,000 characters)");
        }
        SellOutReport report = submitted(companyId, period);
        Instant now = clock.instant();
        report.setStatus(SellOutReport.Status.NEEDS_CORRECTION);
        report.setDecidedAt(now);
        report.setDecidedByUserId(staff.userId());
        report.setCorrectionComment(comment);
        report.setDraftJson(null);
        reports.save(report);
        events.save(new SellOutEvent(report.getId(), "correction_requested", now, StaffCaller.DITHARI, comment));
        audit.success("DISTRIBUTOR_SELL_OUT_CORRECTION", "DistributorSellOutReport", report.getId(), "companyId", companyId,
                "period", report.getPeriod());
        YearMonth p = ProgrammeCalendar.parsePeriod(report.getPeriod());
        String label = ProgrammeCalendar.periodLabel(p);
        Instant correctionDue = correctionDue(report, p, props.safeSellOutDueDay(), props.getSellOutCorrectionDays());
        mailer.sellOutCorrection(companyId, report.getPeriod(), label, comment, ProgrammeCalendar.dateOf(correctionDue).toString());
        notices.publish(companyId, REPORTERS, Set.of(), "sell_out_correction",
                ProgrammeNotices.params("period", label, "comment", comment), "/sell-out/" + report.getPeriod());
        return adminGet(companyId, report.getPeriod());
    }

    @Transactional(readOnly = true)
    public SignedUrlView adminUploadUrl(UUID companyId, String period) {
        return uploadUrl(companyId, period);
    }

    // ── the reminder run ─────────────────────────────────────────────────────────

    /** Daily: "report due" within the reminder window and "overdue" notices, each once per period and state. */
    @Transactional
    public int remind() {
        int sent = 0;
        for (DistributorCompany company : companyRepository.findAllByOrderByNameAsc()) {
            if (!company.isActive()) continue;
            Context ctx = new Context(company.getId());
            for (ReportView report : all(ctx)) {
                YearMonth p = ProgrammeCalendar.parsePeriod(report.period());
                String label = ProgrammeCalendar.periodLabel(p);
                String dueDate = report.correctionDueAt() != null
                        ? ProgrammeCalendar.dateOf(report.correctionDueAt()).toString() : report.dueDate();
                String href = "/sell-out/" + report.period();
                if (report.overdue()) {
                    if (notices.firstTime(company.getId(), "sell_out_overdue", report.period() + ":" + report.status() + ":" + dueDate, ctx.now)) {
                        mailer.sellOutOverdue(company.getId(), report.period(), label, dueDate);
                        notices.publish(company.getId(), REPORTERS, Set.of(), "sell_out_overdue",
                                ProgrammeNotices.params("period", label, "dueDate", dueDate), href);
                        sent++;
                    }
                } else if (report.isCurrent() && ("not_started".equals(report.status()) || "draft".equals(report.status()))
                        && Duration.between(ctx.now, report.dueAt()).compareTo(Duration.ofDays(props.getSellOutReminderDays())) <= 0) {
                    if (notices.firstTime(company.getId(), "sell_out_due", report.period(), ctx.now)) {
                        mailer.sellOutDue(company.getId(), report.period(), label, dueDate);
                        notices.publish(company.getId(), REPORTERS, Set.of(), "sell_out_due",
                                ProgrammeNotices.params("period", label, "dueDate", dueDate), href);
                        sent++;
                    }
                }
            }
        }
        return sent;
    }

    // ── rules ────────────────────────────────────────────────────────────────────

    private List<ReportView> all(Context ctx) {
        List<ReportView> out = new ArrayList<>();
        for (YearMonth p = ctx.current; !p.isBefore(ctx.first); p = p.minusMonths(1)) {
            out.add(view(ctx, p));
        }
        return out;
    }

    private YearMonth period(Context ctx, String key) {
        YearMonth p = ProgrammeCalendar.parsePeriod(key);
        if (p == null || p.isAfter(ctx.current) || p.isBefore(ctx.first)) {
            throw DistributorException.notFound("period_invalid", "There is no report for that month");
        }
        return p;
    }

    private YearMonth editable(Context ctx, String key) {
        YearMonth p = period(ctx, key);
        SellOutReport report = ctx.byPeriod.get(p.toString());
        if (report != null && (report.getStatus() == SellOutReport.Status.SUBMITTED || report.getStatus() == SellOutReport.Status.ACCEPTED)) {
            throw DistributorException.conflict("sell_out_locked", "This report was submitted and can no longer be changed");
        }
        return p;
    }

    private SellOutReport submitted(UUID companyId, String period) {
        SellOutReport report = reports.findByCompanyIdAndPeriod(companyId, period == null ? "" : period.trim())
                .orElseThrow(DistributorException::notFound);
        if (report.getStatus() != SellOutReport.Status.SUBMITTED) {
            throw DistributorException.conflict("final_status", "Only a submitted report can be decided");
        }
        return report;
    }

    private static List<DraftLine> parse(ReportInput input) {
        if (input == null || input.lines() == null) throw DistributorException.invalid("lines", "Send the report's lines");
        if (input.lines().size() > SellOutLines.MAX_LINES) throw DistributorException.invalid("lines", "At most 1,000 lines");
        List<DraftLine> out = new ArrayList<>();
        for (DraftLine line : input.lines()) {
            if (line == null) continue;
            if (len(line.sku()) > 64 || len(line.unitsSold()) > 32 || len(line.unitsOnHand()) > 32 || len(line.resellerId()) > 64
                    || len(line.resellerInput()) > 200) {
                throw DistributorException.invalid("lines", "A line has a value that is too long");
            }
            out.add(new DraftLine(nz(line.sku()), nz(line.unitsSold()), nz(line.unitsOnHand()), nz(line.resellerId()),
                    line.resellerInput() == null || line.resellerInput().isBlank() ? null : line.resellerInput()));
        }
        return out;
    }

    private SellOutLines.Check check(Context ctx, List<DraftLine> draft) {
        Set<String> codes = new HashSet<>();
        draft.forEach(l -> { if (l.sku() != null && !l.sku().isBlank()) codes.add(l.sku()); });
        ctx.skuFacts.putAll(skus.lookup(codes));
        return SellOutLines.check(draft, ctx::canonical, ctx.resellerIds);
    }

    /** Links the CSV a report was imported from (one of the company's own, not used elsewhere), or clears it. */
    private void linkUpload(UUID companyId, SellOutReport report, UUID uploadId) {
        if (uploadId == null) {
            report.setUploadFileId(null);
            return;
        }
        if (uploadId.equals(report.getUploadFileId())) return;
        ProgrammeFile file = files.findByIdAndCompanyId(uploadId, companyId).orElse(null);
        if (file == null || file.getPurpose() != ProgrammeFile.Purpose.SELL_OUT_CSV) {
            throw DistributorException.badRequest("file_invalid", "The imported file was not found. Import it again.");
        }
        if (!file.isAttached()) {
            fileService.attach(companyId, List.of(uploadId), ProgrammeFile.Purpose.SELL_OUT_CSV,
                    ProgrammeFile.OWNER_SELL_OUT_REPORT, report.getId());
        } else if (!file.belongsTo(ProgrammeFile.OWNER_SELL_OUT_REPORT, report.getId())) {
            throw DistributorException.badRequest("file_invalid", "That file belongs to another report. Import it again.");
        }
        report.setUploadFileId(uploadId);
    }

    private Function<String, String> resellerFinder(Context ctx) {
        Map<String, String> byName = new HashMap<>();
        ctx.resellerById.values().forEach(r -> byName.put(r.getCompanyName().trim().toLowerCase(Locale.ROOT), r.getId().toString()));
        return text -> {
            String t = text.trim();
            if (ctx.resellerIds.contains(t.toLowerCase(Locale.ROOT))) return t.toLowerCase(Locale.ROOT);
            return byName.get(t.toLowerCase(Locale.ROOT));
        };
    }

    /** The resubmission deadline: {@code days} after Dithari's request, never before the report's own deadline. */
    static Instant correctionDue(SellOutReport report, YearMonth period, int dueDay, int days) {
        Instant deadline = ProgrammeCalendar.dueAt(period, dueDay);
        if (report.getDecidedAt() == null) return deadline;
        Instant fromDecision = report.getDecidedAt().plus(days, ChronoUnit.DAYS);
        return fromDecision.isAfter(deadline) ? fromDecision : deadline;
    }

    private ReportView view(Context ctx, YearMonth period) {
        SellOutReport record = ctx.byPeriod.get(period.toString());
        String status = record == null ? "not_started" : record.getStatus().api();
        Instant deadline = ProgrammeCalendar.dueAt(period, ctx.dueDay);
        Instant correctionDue = record != null && record.getStatus() == SellOutReport.Status.NEEDS_CORRECTION && record.getDecidedAt() != null
                ? correctionDue(record, period, ctx.dueDay, props.getSellOutCorrectionDays()) : null;
        boolean open = record == null || record.getStatus() == SellOutReport.Status.DRAFT;
        boolean overdue = (open && ctx.now.isAfter(deadline)) || (correctionDue != null && ctx.now.isAfter(correctionDue));
        List<LineView> submitted = record == null ? List.of() : ctx.linesBy.getOrDefault(record.getId(), List.of()).stream()
                .map(l -> new LineView(l.getSku(), l.getUnitsSold(), l.getUnitsOnHand(), l.getResellerId())).toList();
        List<DraftLine> draft = record == null ? null : record.getDraftJson() == null ? null : draftOf(record);
        List<LineView> counted = open && draft != null ? SellOutLines.check(draft, ctx::canonical, ctx.resellerIds).lines() : submitted;
        TotalsView totals = SellOutFigures.totals(counted, period, ctx.pricing);
        List<EventView> history = record == null ? List.of() : ctx.eventsBy.getOrDefault(record.getId(), List.of()).stream()
                .map(e -> new EventView(e.getKind(), e.getOccurredAt(), e.getByName(), e.getComment())).toList();
        return new ReportView(period.toString(), status, submitted, draft,
                record == null ? null : record.getCreatedAt(), record == null ? null : record.getUpdatedAt(),
                record == null ? null : record.getUpdatedBy(), record == null ? null : record.getFirstSubmittedAt(),
                record == null ? null : record.getSubmittedAt(), record == null ? null : record.getSubmittedBy(),
                record == null ? null : record.getDecidedAt(), record == null ? null : record.getCorrectionComment(),
                record == null || record.getUploadFileId() == null ? null : ctx.uploads.get(record.getUploadFileId()),
                history, ProgrammeCalendar.dueDate(period, ctx.dueDay).toString(), deadline, correctionDue, overdue,
                record != null && record.getFirstSubmittedAt() != null && record.getFirstSubmittedAt().isAfter(deadline),
                !ctx.now.isBefore(ProgrammeCalendar.periodEnd(period)),
                open || record.getStatus() == SellOutReport.Status.NEEDS_CORRECTION,
                period.equals(ctx.current), totals);
    }

    private AdminReportView adminView(Context ctx, YearMonth period, CompanyRef company) {
        Map<UUID, String> names = new LinkedHashMap<>();
        ctx.resellerById.values().forEach(r -> names.put(r.getId(), r.getCompanyName()));
        return new AdminReportView(view(ctx, period), company, names);
    }

    private static boolean isReported(ReportView report) {
        return ("submitted".equals(report.status()) || "accepted".equals(report.status())
                || "needs_correction".equals(report.status())) && !report.lines().isEmpty();
    }

    private static List<Period> periods(Collection<ReportView> views) {
        return views.stream().map(v -> new Period(ProgrammeCalendar.parsePeriod(v.period()), v.lines())).toList();
    }

    private static List<DraftLine> draftOf(SellOutReport report) {
        return ProgrammeJson.read(report.getDraftJson(), DRAFT, new ArrayList<>());
    }

    private static int len(String value) {
        return value == null ? 0 : value.length();
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }
}
