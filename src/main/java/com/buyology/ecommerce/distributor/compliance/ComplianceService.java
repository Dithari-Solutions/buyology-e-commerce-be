package com.buyology.ecommerce.distributor.compliance;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import com.buyology.ecommerce.distributor.compliance.ComplianceDocument.Kind;
import com.buyology.ecommerce.distributor.compliance.ComplianceDocument.Status;
import com.buyology.ecommerce.distributor.compliance.ComplianceDtos.AdminDocumentView;
import com.buyology.ecommerce.distributor.compliance.ComplianceDtos.DocumentView;
import com.buyology.ecommerce.distributor.compliance.ComplianceDtos.EventView;
import com.buyology.ecommerce.distributor.compliance.ComplianceDtos.PreviousView;
import com.buyology.ecommerce.distributor.compliance.ComplianceDtos.ReviewInput;
import com.buyology.ecommerce.distributor.compliance.ComplianceDtos.UploadInput;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
import com.buyology.ecommerce.distributor.programme.ProgrammeCalendar;
import com.buyology.ecommerce.distributor.programme.ProgrammeCompanies;
import com.buyology.ecommerce.distributor.programme.ProgrammeInput;
import com.buyology.ecommerce.distributor.programme.ProgrammeMailer;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties;
import com.buyology.ecommerce.distributor.programme.StaffCaller;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFile;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFileRepository;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFileService;
import com.buyology.ecommerce.distributor.programme.notice.ProgrammeNotices;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
 * Compliance documents a distributor keeps valid during its agreement (the dashboard's {@code documents/index.ts}):
 * uploads with an expiry date, Dithari's review, and the daily expiry check (expiring within the warning window,
 * expired), each reminder sent once per document, state and expiry date.
 */
@Service
public class ComplianceService {

    private final ComplianceDocumentRepository documents;
    private final ComplianceDocumentEventRepository events;
    private final ProgrammeFileService files;
    private final ProgrammeFileRepository fileRows;
    private final ProgrammeCompanies companies;
    private final ProgrammeProperties props;
    private final ProgrammeMailer mailer;
    private final ProgrammeNotices notices;
    private final DistributorAudit audit;
    private final StaffCaller staff;
    private final Clock clock;

    @Autowired
    public ComplianceService(ComplianceDocumentRepository documents, ComplianceDocumentEventRepository events,
                             ProgrammeFileService files, ProgrammeFileRepository fileRows, ProgrammeCompanies companies,
                             ProgrammeProperties props, ProgrammeMailer mailer, ProgrammeNotices notices, DistributorAudit audit,
                             StaffCaller staff) {
        this(documents, events, files, fileRows, companies, props, mailer, notices, audit, staff, Clock.systemUTC());
    }

    ComplianceService(ComplianceDocumentRepository documents, ComplianceDocumentEventRepository events, ProgrammeFileService files,
                      ProgrammeFileRepository fileRows, ProgrammeCompanies companies, ProgrammeProperties props,
                      ProgrammeMailer mailer, ProgrammeNotices notices, DistributorAudit audit, StaffCaller staff, Clock clock) {
        this.documents = documents;
        this.events = events;
        this.files = files;
        this.fileRows = fileRows;
        this.companies = companies;
        this.props = props;
        this.mailer = mailer;
        this.notices = notices;
        this.audit = audit;
        this.staff = staff;
        this.clock = clock;
    }

    /** Approved, expiring (within the warning window) or expired, from the expiry date. */
    record Validity(String state, Long days) {}

    static Validity validity(LocalDate expiresOn, LocalDate today, int warningDays) {
        if (expiresOn == null) return new Validity("approved", null);
        long days = ProgrammeCalendar.daysBetween(today, expiresOn);
        if (days < 0) return new Validity("expired", days);
        if (days <= warningDays) return new Validity("expiring", days);
        return new Validity("approved", days);
    }

    // ── distributor ──────────────────────────────────────────────────────────────

    /** All six kinds, in the dashboard's order (missing ones included). */
    @Transactional(readOnly = true)
    public List<DocumentView> list(UUID companyId) {
        Map<Kind, ComplianceDocument> stored = new HashMap<>();
        documents.findByCompanyId(companyId).forEach(d -> stored.put(d.getKind(), d));
        return views(stored, ProgrammeCalendar.today(clock), true);
    }

    @Transactional
    public DocumentView upload(DistributorPrincipal me, String kindValue, UploadInput input) {
        Kind kind = kind(kindValue);
        if (input == null || input.file() == null || input.file().id() == null) {
            throw DistributorException.badRequest("file_invalid", "Upload the document first");
        }
        LocalDate expiresOn = ProgrammeInput.date(input.expiresOn(), "expiresOn");
        LocalDate today = ProgrammeCalendar.today(clock);
        if (!expiresOn.isAfter(today)) throw DistributorException.badRequest("document_expiry_past", "The expiry date must be after today");
        ComplianceDocument doc = documents.findByCompanyIdAndKind(me.companyId(), kind).orElse(null);
        Instant now = clock.instant();
        if (doc == null) {
            doc = new ComplianceDocument();
            doc.setCompanyId(me.companyId());
            doc.setKind(kind);
        } else if (doc.getStatus() == Status.APPROVED) {
            // The approved copy stays on file while the replacement is reviewed.
            doc.setPreviousFileId(doc.getFileId());
            doc.setPreviousExpiresOn(doc.getExpiresOn());
            doc.setPreviousApprovedAt(doc.getReviewedAt() != null ? doc.getReviewedAt() : doc.getUploadedAt());
        }
        doc.setStatus(Status.UNDER_REVIEW);
        doc.setExpiresOn(expiresOn);
        doc.setUploadedAt(now);
        doc.setUploadedBy(me.name());
        doc.setReviewedAt(null);
        doc.setReviewedByUserId(null);
        doc.setReason(null);
        doc.setRemindedFor(null);
        UUID fileId = input.file().id();
        doc.setFileId(fileId);
        ComplianceDocument saved = documents.saveAndFlush(doc);
        files.attach(me.companyId(), List.of(fileId), ProgrammeFile.Purpose.COMPLIANCE_DOCUMENT,
                ProgrammeFile.OWNER_COMPLIANCE_DOCUMENT, saved.getId());
        events.save(new ComplianceDocumentEvent(saved.getId(), "under_review", now, me.name(), null));
        audit.success("DISTRIBUTOR_DOCUMENT_UPLOAD", "DistributorComplianceDocument", saved.getId(), "kind", kind.api(),
                "expiresOn", expiresOn.toString());
        mailer.staffDocumentUploaded(companies.get(me.companyId()).getName(), kind.label());
        return one(saved, today);
    }

    @Transactional(readOnly = true)
    public SignedUrlView fileUrl(UUID companyId, String kindValue, UUID fileId) {
        ComplianceDocument doc = documents.findByCompanyIdAndKind(companyId, kind(kindValue)).orElseThrow(DistributorException::notFound);
        if (!fileId.equals(doc.getFileId()) && !fileId.equals(doc.getPreviousFileId())) throw DistributorException.notFound();
        return files.url(companyId, fileId, ProgrammeFile.OWNER_COMPLIANCE_DOCUMENT, List.of(doc.getId()));
    }

    // ── Dithari ──────────────────────────────────────────────────────────────────

    /** Without a company, the stored documents of every company (optionally in one state); with one, all six kinds. */
    @Transactional(readOnly = true)
    public List<AdminDocumentView> adminList(UUID companyId, String state) {
        String wanted = state == null || state.isBlank() ? null : state.trim().toLowerCase(Locale.ROOT);
        LocalDate today = ProgrammeCalendar.today(clock);
        List<AdminDocumentView> out = new ArrayList<>();
        if (companyId != null) {
            CompanyRef ref = companies.ref(companyId);
            if (ref == null) throw DistributorException.badRequest("company_not_found", "That distributor was not found");
            for (DocumentView view : list(companyId)) {
                if (wanted == null || wanted.equals(view.state())) out.add(new AdminDocumentView(view, ref));
            }
            return out;
        }
        List<ComplianceDocument> all = documents.findAllByOrderByUpdatedAtDesc();
        Map<UUID, CompanyRef> refs = companies.refs(all.stream().map(ComplianceDocument::getCompanyId).toList());
        for (ComplianceDocument doc : all) {
            DocumentView view = one(doc, today);
            if (wanted == null || wanted.equals(view.state())) out.add(new AdminDocumentView(view, refs.get(doc.getCompanyId())));
            if (out.size() >= 500) break;
        }
        return out;
    }

    @Transactional
    public AdminDocumentView review(UUID companyId, String kindValue, ReviewInput input) {
        Kind kind = kind(kindValue);
        String decision = input == null || input.decision() == null ? "" : input.decision().trim().toLowerCase(Locale.ROOT);
        if (!decision.equals("approved") && !decision.equals("rejected")) throw DistributorException.invalid("decision", "Choose approved or rejected");
        String reason = ProgrammeInput.optional(input.reason(), 1000, "reason");
        if (decision.equals("rejected") && reason == null) throw DistributorException.badRequest("reason_required", "Say why the document is rejected");
        ComplianceDocument doc = documents.findByCompanyIdAndKind(companyId, kind).orElseThrow(DistributorException::notFound);
        if (doc.getStatus() != Status.UNDER_REVIEW) throw DistributorException.conflict("final_status", "Only a document under review can be decided");
        Instant now = clock.instant();
        boolean approved = decision.equals("approved");
        doc.setStatus(approved ? Status.APPROVED : Status.REJECTED);
        doc.setReviewedAt(now);
        doc.setReviewedByUserId(staff.userId());
        doc.setReason(approved ? null : reason);
        if (approved) {
            doc.setPreviousFileId(null);
            doc.setPreviousExpiresOn(null);
            doc.setPreviousApprovedAt(null);
        }
        doc.setRemindedFor(null);
        documents.save(doc);
        events.save(new ComplianceDocumentEvent(doc.getId(), doc.getStatus().api(), now, StaffCaller.DITHARI_LOWER, reason));
        audit.success("DISTRIBUTOR_DOCUMENT_REVIEW", "DistributorComplianceDocument", doc.getId(), "kind", kind.api(), "decision", decision);
        mailer.documentReviewed(companyId, kind.label(), approved, reason);
        notices.publish(companyId, Set.of(Role.OWNER), Set.of(), "document_reviewed",
                ProgrammeNotices.params("kind", kind.api(), "status", doc.getStatus().api()), "/documents");
        LocalDate today = ProgrammeCalendar.today(clock);
        return new AdminDocumentView(one(doc, today), companies.ref(companyId));
    }

    @Transactional(readOnly = true)
    public SignedUrlView adminFileUrl(UUID companyId, String kindValue, UUID fileId) {
        return fileUrl(companyId, kindValue, fileId);
    }

    // ── the daily expiry check ───────────────────────────────────────────────────

    @Transactional
    public int remind() {
        LocalDate today = ProgrammeCalendar.today(clock);
        int sent = 0;
        Map<UUID, DistributorCompany> companyCache = new HashMap<>();
        for (ComplianceDocument doc : documents.findByStatus(Status.APPROVED)) {
            Validity v = validity(doc.getExpiresOn(), today, props.getDocumentExpiryWarningDays());
            if (!v.state().equals("expiring") && !v.state().equals("expired")) continue;
            String key = v.state() + ":" + doc.getExpiresOn();
            if (key.equals(doc.getRemindedFor())) continue;
            DistributorCompany company = companyCache.computeIfAbsent(doc.getCompanyId(), companies::get);
            if (!company.isActive()) continue;
            doc.setRemindedFor(key);
            documents.save(doc);
            long days = Math.abs(v.days() == null ? 0 : v.days());
            mailer.documentExpiry(doc.getCompanyId(), company.getName(), doc.getKind().label(), v.state().equals("expired"), days,
                    doc.getExpiresOn().toString());
            notices.publish(doc.getCompanyId(), Set.of(Role.OWNER), Set.of(), "document_expiry",
                    ProgrammeNotices.params("kind", doc.getKind().api(), "status", v.state(), "days", days), "/documents");
            sent++;
        }
        return sent;
    }

    // ── helpers ──────────────────────────────────────────────────────────────────

    private static Kind kind(String value) {
        Kind kind = Kind.fromApi(value);
        if (kind == null) throw DistributorException.notFound("document_kind_invalid", "Unknown document kind");
        return kind;
    }

    private DocumentView one(ComplianceDocument doc, LocalDate today) {
        return views(Map.of(doc.getKind(), doc), today, false).get(0);
    }

    /** Views of the stored documents; with {@code allKinds}, every kind in order, the missing ones included. */
    private List<DocumentView> views(Map<Kind, ComplianceDocument> stored, LocalDate today, boolean allKinds) {
        Set<UUID> docIds = new HashSet<>();
        Set<UUID> fileIds = new HashSet<>();
        stored.values().forEach(d -> {
            docIds.add(d.getId());
            fileIds.add(d.getFileId());
            if (d.getPreviousFileId() != null) fileIds.add(d.getPreviousFileId());
        });
        Map<UUID, StoredFileView> fileViews = new HashMap<>();
        if (!fileIds.isEmpty()) fileRows.findAllById(fileIds).forEach(f -> fileViews.put(f.getId(), ProgrammeFileService.view(f)));
        Map<UUID, List<EventView>> history = new HashMap<>();
        if (!docIds.isEmpty()) {
            events.findByDocumentIdInOrderByOccurredAtAsc(docIds).forEach(e -> history.computeIfAbsent(e.getDocumentId(),
                    k -> new ArrayList<>()).add(new EventView(e.getStatus(), e.getOccurredAt(), e.getByName(), e.getNote())));
        }
        int warning = props.getDocumentExpiryWarningDays();
        List<DocumentView> out = new ArrayList<>();
        for (Kind kind : Kind.values()) {
            ComplianceDocument d = stored.get(kind);
            if (d == null) {
                if (!allKinds) continue;
                out.add(new DocumentView(kind.api(), "missing", null, null, null, null, null, null, null, List.of(), "missing", null, null));
                continue;
            }
            Validity own = validity(d.getExpiresOn(), today, warning);
            String state = d.getStatus() == Status.APPROVED ? own.state() : d.getStatus().api();
            PreviousView previous = d.getPreviousFileId() == null ? null
                    : new PreviousView(fileViews.get(d.getPreviousFileId()), d.getPreviousExpiresOn(), d.getPreviousApprovedAt());
            String previousState = d.getPreviousFileId() == null ? null : validity(d.getPreviousExpiresOn(), today, warning).state();
            out.add(new DocumentView(kind.api(), d.getStatus().api(), fileViews.get(d.getFileId()), d.getExpiresOn(), d.getUploadedAt(),
                    d.getUploadedBy(), d.getReviewedAt(), d.getReason(), previous, history.getOrDefault(d.getId(), List.of()), state,
                    own.days(), previousState));
        }
        return out;
    }

    /** Every company's documents for the summary, by kind state, without the file details. */
    static List<String> kindsIn(Collection<DocumentView> docs, String... states) {
        Set<String> wanted = Set.of(states);
        return docs.stream().filter(d -> wanted.contains(d.state())).map(DocumentView::kind).toList();
    }
}
