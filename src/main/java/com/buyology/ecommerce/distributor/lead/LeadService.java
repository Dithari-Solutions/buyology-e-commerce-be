package com.buyology.ecommerce.distributor.lead;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import com.buyology.ecommerce.distributor.lead.DistributorLead.DeclineReason;
import com.buyology.ecommerce.distributor.lead.DistributorLead.Frequency;
import com.buyology.ecommerce.distributor.lead.DistributorLead.Kind;
import com.buyology.ecommerce.distributor.lead.DistributorLead.LostReason;
import com.buyology.ecommerce.distributor.lead.DistributorLead.Source;
import com.buyology.ecommerce.distributor.lead.DistributorLead.Status;
import com.buyology.ecommerce.distributor.lead.LeadDtos.AdminLeadView;
import com.buyology.ecommerce.distributor.lead.LeadDtos.AssignmentView;
import com.buyology.ecommerce.distributor.lead.LeadDtos.ConvertInput;
import com.buyology.ecommerce.distributor.lead.LeadDtos.EventView;
import com.buyology.ecommerce.distributor.lead.LeadDtos.InterestInput;
import com.buyology.ecommerce.distributor.lead.LeadDtos.InterestView;
import com.buyology.ecommerce.distributor.lead.LeadDtos.LeadCounts;
import com.buyology.ecommerce.distributor.lead.LeadDtos.LeadInput;
import com.buyology.ecommerce.distributor.lead.LeadDtos.LeadView;
import com.buyology.ecommerce.distributor.lead.LeadDtos.NoteInput;
import com.buyology.ecommerce.distributor.lead.LeadDtos.NoteView;
import com.buyology.ecommerce.distributor.lead.LeadDtos.ReasonInput;
import com.buyology.ecommerce.distributor.lead.LeadDtos.ReassignInput;
import com.buyology.ecommerce.distributor.lead.LeadDtos.ResellerRef;
import com.buyology.ecommerce.distributor.lead.LeadDtos.StepInput;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.programme.ProgrammeCompanies;
import com.buyology.ecommerce.distributor.programme.ProgrammeInput;
import com.buyology.ecommerce.distributor.programme.ProgrammeJson;
import com.buyology.ecommerce.distributor.programme.ProgrammeMailer;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties;
import com.buyology.ecommerce.distributor.programme.StaffCaller;
import com.buyology.ecommerce.distributor.programme.Territory;
import com.buyology.ecommerce.distributor.programme.notice.ProgrammeNotices;
import com.buyology.ecommerce.distributor.reseller.DistributorReseller;
import com.buyology.ecommerce.distributor.reseller.DistributorResellerRepository;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.InviteInput;
import com.buyology.ecommerce.distributor.reseller.ResellerService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Leads Dithari passes on to distributors (the dashboard's {@code leads/index.ts}): assignment, the response window,
 * the pipeline after accepting, conversion into a reseller invite, notes and history, reassignment, and the
 * reminder run.
 */
@Service
public class LeadService {

    static final Set<Status> OPEN = EnumSet.of(Status.ACCEPTED, Status.CONTACTED, Status.QUALIFIED);
    private static final Set<Role> WORKERS = Set.of(Role.OWNER, Role.BUYER);
    private static final Duration HOUR = Duration.ofHours(1);

    private final DistributorLeadRepository leads;
    private final LeadEventRepository events;
    private final LeadNoteRepository notes;
    private final DistributorResellerRepository resellers;
    private final ResellerService resellerService;
    private final ProgrammeCompanies companies;
    private final ProgrammeProperties props;
    private final ProgrammeMailer mailer;
    private final ProgrammeNotices notices;
    private final DistributorAudit audit;
    private final StaffCaller staff;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    @Autowired
    public LeadService(DistributorLeadRepository leads, LeadEventRepository events, LeadNoteRepository notes,
                       DistributorResellerRepository resellers, ResellerService resellerService, ProgrammeCompanies companies,
                       ProgrammeProperties props, ProgrammeMailer mailer, ProgrammeNotices notices, DistributorAudit audit,
                       StaffCaller staff, JdbcTemplate jdbc) {
        this(leads, events, notes, resellers, resellerService, companies, props, mailer, notices, audit, staff, jdbc,
                Clock.systemUTC());
    }

    LeadService(DistributorLeadRepository leads, LeadEventRepository events, LeadNoteRepository notes,
                DistributorResellerRepository resellers, ResellerService resellerService, ProgrammeCompanies companies,
                ProgrammeProperties props, ProgrammeMailer mailer, ProgrammeNotices notices, DistributorAudit audit,
                StaffCaller staff, JdbcTemplate jdbc, Clock clock) {
        this.leads = leads;
        this.events = events;
        this.notes = notes;
        this.resellers = resellers;
        this.resellerService = resellerService;
        this.companies = companies;
        this.props = props;
        this.mailer = mailer;
        this.notices = notices;
        this.audit = audit;
        this.staff = staff;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    // ── distributor ──────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<LeadView> list(UUID companyId) {
        List<DistributorLead> own = leads.findByCompanyIdOrderByAssignedAtDesc(companyId);
        return views(own, true);
    }

    @Transactional(readOnly = true)
    public LeadView get(UUID companyId, String id) {
        return views(List.of(own(companyId, id)), true).get(0);
    }

    @Transactional(readOnly = true)
    public LeadCounts counts(UUID companyId) {
        Instant now = clock.instant();
        long waiting = 0;
        long overdue = 0;
        long dueSoon = 0;
        long open = 0;
        for (DistributorLead lead : leads.findByCompanyIdOrderByAssignedAtDesc(companyId)) {
            if (lead.getStatus() == Status.NEW) {
                waiting++;
                if (isOverdue(lead, now)) overdue++;
                if (isDueSoon(lead, now)) dueSoon++;
            } else if (OPEN.contains(lead.getStatus())) {
                open++;
            }
        }
        return new LeadCounts(waiting, overdue, dueSoon, open);
    }

    @Transactional
    public LeadView accept(DistributorPrincipal me, String id) {
        DistributorLead lead = own(me.companyId(), id);
        Instant now = respond(lead);
        lead.setStatus(Status.ACCEPTED);
        lead.setRespondedAt(now);
        leads.save(lead);
        events.save(new LeadEvent(lead.getId(), lead.getCompanyId(), "accepted", now, me.name()).late(now.isAfter(lead.getRespondBy())));
        audit.success("DISTRIBUTOR_LEAD_ACCEPT", "DistributorLead", lead.getNumber(), "companyId", me.companyId());
        return get(me.companyId(), lead.getNumber());
    }

    @Transactional
    public LeadView decline(DistributorPrincipal me, String id, ReasonInput input) {
        DeclineReason reason = input == null ? null : DistributorLead.fromApi(DeclineReason.class, input.reason());
        String detail = detail(input == null ? null : input.detail(), reason == DeclineReason.OTHER);
        if (reason == null) throw DistributorException.badRequest("reason_required", "Choose why you decline the lead");
        DistributorLead lead = own(me.companyId(), id);
        Instant now = respond(lead);
        lead.setStatus(Status.DECLINED);
        lead.setRespondedAt(now);
        lead.setDeclineReason(reason);
        lead.setReasonDetail(detail);
        leads.save(lead);
        events.save(new LeadEvent(lead.getId(), lead.getCompanyId(), "declined", now, me.name())
                .reason(DistributorLead.api(reason)).detail(detail).late(now.isAfter(lead.getRespondBy())));
        audit.success("DISTRIBUTOR_LEAD_DECLINE", "DistributorLead", lead.getNumber(), "reason", DistributorLead.api(reason));
        mailer.staffLeadDeclined(companies.get(me.companyId()).getName(), lead.getNumber(), lead.getLeadCompany(),
                DistributorLead.api(reason));
        return get(me.companyId(), lead.getNumber());
    }

    @Transactional
    public LeadView advance(DistributorPrincipal me, String id, StepInput input) {
        String step = input == null || input.step() == null ? "" : input.step().trim().toLowerCase(Locale.ROOT);
        DistributorLead lead = own(me.companyId(), id);
        Status next = nextStep(lead.getStatus());
        if (next == null || !DistributorLead.api(next).equals(step)) {
            throw DistributorException.conflict("lead_step", "The lead cannot move to that step now");
        }
        lead.setStatus(next);
        leads.save(lead);
        events.save(new LeadEvent(lead.getId(), lead.getCompanyId(), step, clock.instant(), me.name()));
        audit.success("DISTRIBUTOR_LEAD_STEP", "DistributorLead", lead.getNumber(), "to", step);
        return get(me.companyId(), lead.getNumber());
    }

    @Transactional
    public LeadView lost(DistributorPrincipal me, String id, ReasonInput input) {
        LostReason reason = input == null ? null : DistributorLead.fromApi(LostReason.class, input.reason());
        String detail = detail(input == null ? null : input.detail(), reason == LostReason.OTHER);
        if (reason == null) throw DistributorException.badRequest("reason_required", "Choose why the lead was lost");
        DistributorLead lead = own(me.companyId(), id);
        if (!OPEN.contains(lead.getStatus())) throw DistributorException.conflict("lead_step", "Only a lead being worked can be lost");
        lead.setStatus(Status.LOST);
        lead.setLostReason(reason);
        lead.setReasonDetail(detail);
        leads.save(lead);
        events.save(new LeadEvent(lead.getId(), lead.getCompanyId(), "lost", clock.instant(), me.name())
                .reason(DistributorLead.api(reason)).detail(detail));
        audit.success("DISTRIBUTOR_LEAD_LOST", "DistributorLead", lead.getNumber(), "reason", DistributorLead.api(reason));
        return get(me.companyId(), lead.getNumber());
    }

    /**
     * Converts a qualified lead. A reseller application always becomes a reseller invite, linked both ways; a
     * customer enquiry does when asked. Allowed to whoever may work leads, as in the dashboard.
     */
    @Transactional
    public LeadView convert(DistributorPrincipal me, String id, ConvertInput input) {
        if (input == null) throw DistributorException.invalid("createReseller", "Say whether to create a reseller");
        DistributorLead lead = own(me.companyId(), id);
        if (lead.getStatus() != Status.QUALIFIED) throw DistributorException.conflict("lead_step", "Only a qualified lead can be converted");
        boolean create = lead.getKind() == Kind.RESELLER_APPLICATION || Boolean.TRUE.equals(input.createReseller());
        if (create) {
            DistributorReseller reseller = resellerService.createInvite(me, new InviteInput(lead.getLeadCompany(),
                    lead.getContactName(), lead.getEmail(), lead.getPhone(), lead.getCity(), lead.getCountry(),
                    input.priceLevel(), input.accountManagerId()), lead.getNumber());
            lead.setResellerId(reseller.getId());
        }
        lead.setStatus(Status.CONVERTED);
        leads.save(lead);
        events.save(new LeadEvent(lead.getId(), lead.getCompanyId(), "converted", clock.instant(), me.name()));
        audit.success("DISTRIBUTOR_LEAD_CONVERT", "DistributorLead", lead.getNumber(), "reseller", lead.getResellerId());
        return get(me.companyId(), lead.getNumber());
    }

    @Transactional
    public LeadView addNote(DistributorPrincipal me, String id, NoteInput input) {
        String text = input == null || input.text() == null ? "" : input.text().trim();
        if (text.isEmpty() || text.length() > 2000) throw DistributorException.badRequest("note_required", "Write a note (up to 2,000 characters)");
        DistributorLead lead = own(me.companyId(), id);
        notes.save(new LeadNote(lead.getId(), lead.getCompanyId(), me.memberId(), me.name(), text, clock.instant()));
        audit.success("DISTRIBUTOR_LEAD_NOTE", "DistributorLead", lead.getNumber(), "length", text.length());
        return get(me.companyId(), lead.getNumber());
    }

    // ── Dithari staff ────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AdminLeadView> adminList(UUID companyId, String status, String q) {
        Status wanted = DistributorLead.fromApi(Status.class, status);
        if (status != null && !status.isBlank() && wanted == null) throw DistributorException.invalid("status", "Unknown status");
        String needle = q == null || q.isBlank() ? null : q.trim().toLowerCase(Locale.ROOT);
        List<DistributorLead> found = new ArrayList<>();
        for (DistributorLead lead : leads.findForAdmin(companyId, wanted)) {
            if (needle == null || contains(lead.getNumber(), needle) || contains(lead.getLeadCompany(), needle)
                    || contains(lead.getContactName(), needle) || contains(lead.getEmail(), needle)) {
                found.add(lead);
            }
            if (found.size() >= 500) break;
        }
        return adminViews(found);
    }

    @Transactional(readOnly = true)
    public AdminLeadView adminGet(String id) {
        return adminViews(List.of(any(id))).get(0);
    }

    @Transactional
    public AdminLeadView create(LeadInput input) {
        if (input == null) throw DistributorException.invalid("company", "Fill in the lead");
        DistributorCompany company = companies.active(input.companyId());
        DistributorLead lead = new DistributorLead();
        apply(lead, input, true);
        // Microseconds, as Postgres stores them: the assignment start must compare equal after a reload.
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        lead.setNumber(nextNumber());
        lead.setCompanyId(company.getId());
        lead.setStatus(Status.NEW);
        lead.setAssignedAt(now);
        lead.setRespondBy(now.plus(Duration.ofHours(props.getLeadResponseHours())));
        lead.setCreatedByUserId(staff.userId());
        lead.setCreatedAt(now);
        DistributorLead saved = leads.saveAndFlush(lead);
        events.save(new LeadEvent(saved.getId(), company.getId(), "assigned", now, StaffCaller.DITHARI));
        audit.success("DISTRIBUTOR_LEAD_CREATE", "DistributorLead", saved.getNumber(), "companyId", company.getId(),
                "kind", DistributorLead.api(saved.getKind()));
        announce(saved);
        return adminGet(saved.getNumber());
    }

    @Transactional
    public AdminLeadView update(String id, LeadInput input) {
        DistributorLead lead = any(id);
        if (lead.getStatus() == Status.CONVERTED) throw DistributorException.conflict("lead_converted", "A converted lead cannot be changed");
        if (input != null) apply(lead, input, false);
        leads.save(lead);
        audit.success("DISTRIBUTOR_LEAD_UPDATE", "DistributorLead", lead.getNumber());
        return adminGet(lead.getNumber());
    }

    /** Gives the lead to another distributor with a fresh response window; the previous one no longer sees it. */
    @Transactional
    public AdminLeadView reassign(String id, ReassignInput input) {
        DistributorLead lead = any(id);
        if (lead.getStatus() == Status.CONVERTED) throw DistributorException.conflict("lead_converted", "A converted lead cannot be reassigned");
        DistributorCompany company = companies.active(input == null ? null : input.companyId());
        if (company.getId().equals(lead.getCompanyId())) {
            throw DistributorException.invalid("companyId", "The lead is already assigned to this distributor");
        }
        String note = ProgrammeInput.optional(input.note(), 500, "note");
        UUID from = lead.getCompanyId();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        lead.setCompanyId(company.getId());
        lead.setStatus(Status.NEW);
        lead.setAssignedAt(now);
        lead.setRespondBy(now.plus(Duration.ofHours(props.getLeadResponseHours())));
        lead.setRespondedAt(null);
        lead.setDeclineReason(null);
        lead.setLostReason(null);
        lead.setReasonDetail(null);
        lead.setReminderSentAt(null);
        lead.setOverdueNotifiedAt(null);
        leads.save(lead);
        events.save(new LeadEvent(lead.getId(), company.getId(), "assigned", now, StaffCaller.DITHARI).detail(note));
        audit.success("DISTRIBUTOR_LEAD_REASSIGN", "DistributorLead", lead.getNumber(), "from", from, "to", company.getId());
        announce(lead);
        return adminGet(lead.getNumber());
    }

    // ── the reminder run ─────────────────────────────────────────────────────────

    /**
     * Leads waiting for an answer: a reminder when {@code lead-reminder-hours} or fewer are left, and an overdue
     * notice (to the distributor and Dithari staff) once the deadline has passed, each once per assignment.
     */
    @Transactional
    public int remind() {
        Instant now = clock.instant();
        Duration window = Duration.ofHours(Math.max(props.getLeadReminderHours(), 1));
        int sent = 0;
        for (DistributorLead lead : leads.findByStatusAndRespondByBefore(Status.NEW, now.plus(window))) {
            String href = "/leads/" + lead.getNumber();
            if (now.isAfter(lead.getRespondBy())) {
                if (lead.getOverdueNotifiedAt() != null) continue;
                lead.setOverdueNotifiedAt(now);
                leads.save(lead);
                mailer.leadOverdue(lead.getCompanyId(), companies.get(lead.getCompanyId()).getName(), lead.getNumber(),
                        lead.getLeadCompany());
                notices.publish(lead.getCompanyId(), WORKERS, Set.of(), "lead_overdue",
                        ProgrammeNotices.params("company", lead.getLeadCompany()), href);
                sent++;
            } else if (lead.getReminderSentAt() == null) {
                long hoursLeft = Math.max(1, (Duration.between(now, lead.getRespondBy()).toMinutes() + 59) / 60);
                lead.setReminderSentAt(now);
                leads.save(lead);
                mailer.leadDueSoon(lead.getCompanyId(), lead.getNumber(), lead.getLeadCompany(), hoursLeft);
                notices.publish(lead.getCompanyId(), WORKERS, Set.of(), "lead_due_soon",
                        ProgrammeNotices.params("company", lead.getLeadCompany(), "hours", hoursLeft), href);
                sent++;
            }
        }
        return sent;
    }

    // ── rules ────────────────────────────────────────────────────────────────────

    /** The next pipeline step a person moves the lead to by hand. */
    static Status nextStep(Status status) {
        if (status == Status.ACCEPTED) return Status.CONTACTED;
        if (status == Status.CONTACTED) return Status.QUALIFIED;
        return null;
    }

    boolean isOverdue(DistributorLead lead, Instant now) {
        return lead.getStatus() == Status.NEW && now.isAfter(lead.getRespondBy());
    }

    boolean isDueSoon(DistributorLead lead, Instant now) {
        if (lead.getStatus() != Status.NEW || now.isAfter(lead.getRespondBy())) return false;
        return Duration.between(now, lead.getRespondBy()).compareTo(Duration.ofHours(props.getLeadDueSoonHours())) < 0;
    }

    private Instant respond(DistributorLead lead) {
        if (lead.getStatus() != Status.NEW) throw DistributorException.conflict("lead_answered", "This lead was already answered");
        return clock.instant();
    }

    /** Free text with a reason; "other" needs at least three characters of it. */
    private static String detail(String value, boolean required) {
        String detail = value == null ? "" : value.trim();
        if (detail.length() > 500) throw DistributorException.badRequest("reason_required", "Keep the explanation under 500 characters");
        if (required && detail.length() < 3) throw DistributorException.badRequest("reason_required", "Explain the reason in a few words");
        return detail.isEmpty() ? null : detail;
    }

    private void apply(DistributorLead lead, LeadInput input, boolean creating) {
        if (creating || input.kind() != null) {
            Kind kind = DistributorLead.fromApi(Kind.class, input.kind());
            if (kind == null) throw DistributorException.invalid("kind", "Choose the kind of lead");
            lead.setKind(kind);
        }
        if (creating || input.source() != null) {
            Source source = DistributorLead.fromApi(Source.class, input.source());
            if (source == null) throw DistributorException.invalid("source", "Choose where the lead came from");
            lead.setSource(source);
        }
        if (creating || input.company() != null) lead.setLeadCompany(ProgrammeInput.text(input.company(), 2, 120, "company"));
        if (creating || input.contactName() != null) lead.setContactName(ProgrammeInput.text(input.contactName(), 2, 80, "contactName"));
        if (creating || input.email() != null) lead.setEmail(ProgrammeInput.email(input.email(), "email"));
        if (creating || input.phone() != null) lead.setPhone(ProgrammeInput.phone(input.phone(), "phone"));
        if (creating || input.city() != null) lead.setCity(ProgrammeInput.text(input.city(), 1, 60, "city"));
        if (creating || input.country() != null) {
            String country = Territory.alpha2(input.country());
            if (country == null) throw DistributorException.invalid("country", "Choose a country");
            lead.setCountry(country);
        }
        if (creating || input.interest() != null) applyInterest(lead, input.interest());
        if (creating || input.message() != null) lead.setMessage(ProgrammeInput.text(input.message(), 1, 2000, "message"));
    }

    private static void applyInterest(DistributorLead lead, InterestInput interest) {
        if (interest == null) throw DistributorException.invalid("interest", "Describe what the lead is interested in");
        Set<String> categories = new LinkedHashSet<>();
        if (interest.categories() != null) {
            for (String category : interest.categories()) {
                String c = category == null ? "" : category.trim();
                if (c.isEmpty() || c.length() > 80) throw DistributorException.invalid("interest.categories", "Each category is 1 to 80 characters");
                categories.add(c);
            }
        }
        if (categories.size() > 10) throw DistributorException.invalid("interest.categories", "At most 10 categories");
        Integer units = interest.units();
        if (units == null || units < 1 || units > 1_000_000) throw DistributorException.invalid("interest.units", "Units must be 1 to 1,000,000");
        Frequency frequency = DistributorLead.fromApi(Frequency.class, interest.frequency());
        if (frequency == null) throw DistributorException.invalid("interest.frequency", "Choose monthly or one_off");
        lead.setInterestCategories(ProgrammeJson.write(new ArrayList<>(categories)));
        lead.setInterestUnits(units);
        lead.setInterestFrequency(frequency);
    }

    private void announce(DistributorLead lead) {
        int hours = props.getLeadResponseHours();
        mailer.leadAssigned(lead.getCompanyId(), lead.getNumber(), lead.getLeadCompany(), hours);
        notices.publish(lead.getCompanyId(), WORKERS, Set.of(), "lead_assigned",
                ProgrammeNotices.params("company", lead.getLeadCompany(), "hours", hours), "/leads/" + lead.getNumber());
    }

    private String nextNumber() {
        Long value = jdbc.queryForObject("SELECT nextval('distributor_lead_seq')", Long.class);
        return "LD-" + (value == null ? 0 : value);
    }

    private DistributorLead own(UUID companyId, String id) {
        DistributorLead lead = find(id);
        if (lead == null || !lead.getCompanyId().equals(companyId)) throw DistributorException.notFound();
        return lead;
    }

    private DistributorLead any(String id) {
        DistributorLead lead = find(id);
        if (lead == null) throw DistributorException.notFound();
        return lead;
    }

    private DistributorLead find(String id) {
        if (id == null || id.isBlank()) return null;
        UUID uuid = ProgrammeInput.uuid(id);
        if (uuid != null) return leads.findById(uuid).orElse(null);
        return leads.findByNumber(id.trim().toUpperCase(Locale.ROOT)).orElse(null);
    }

    private static boolean contains(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    // ── views ────────────────────────────────────────────────────────────────────

    private List<LeadView> views(List<DistributorLead> list, boolean forDistributor) {
        if (list.isEmpty()) return List.of();
        Collection<UUID> ids = list.stream().map(DistributorLead::getId).toList();
        Map<UUID, List<LeadNote>> notesBy = new HashMap<>();
        notes.findByLeadIdInOrderByCreatedAtDesc(ids).forEach(n -> notesBy.computeIfAbsent(n.getLeadId(), k -> new ArrayList<>()).add(n));
        Map<UUID, List<LeadEvent>> eventsBy = new HashMap<>();
        events.findByLeadIdInOrderByOccurredAtAsc(ids).forEach(e -> eventsBy.computeIfAbsent(e.getLeadId(), k -> new ArrayList<>()).add(e));
        Set<UUID> resellerIds = new HashSet<>();
        list.forEach(l -> { if (l.getResellerId() != null) resellerIds.add(l.getResellerId()); });
        Map<UUID, DistributorReseller> resellerById = new HashMap<>();
        if (!resellerIds.isEmpty()) resellers.findByIdIn(resellerIds).forEach(r -> resellerById.put(r.getId(), r));
        Instant now = clock.instant();
        List<LeadView> out = new ArrayList<>();
        for (DistributorLead lead : list) {
            List<LeadNote> leadNotes = notesBy.getOrDefault(lead.getId(), List.of());
            List<LeadEvent> leadEvents = eventsBy.getOrDefault(lead.getId(), List.of());
            if (forDistributor) {
                // Only the current assignment: what another distributor wrote before a reassignment stays theirs.
                leadNotes = leadNotes.stream().filter(n -> n.getCompanyId().equals(lead.getCompanyId())
                        && !n.getCreatedAt().isBefore(lead.getAssignedAt())).toList();
                leadEvents = leadEvents.stream().filter(e -> e.getCompanyId().equals(lead.getCompanyId())
                        && !e.getOccurredAt().isBefore(lead.getAssignedAt())).toList();
            }
            DistributorReseller reseller = lead.getResellerId() == null ? null : resellerById.get(lead.getResellerId());
            if (reseller != null && forDistributor && !reseller.getCompanyId().equals(lead.getCompanyId())) reseller = null;
            out.add(view(lead, leadNotes, leadEvents, reseller, now));
        }
        return out;
    }

    private LeadView view(DistributorLead lead, List<LeadNote> leadNotes, List<LeadEvent> leadEvents, DistributorReseller reseller,
                          Instant now) {
        return new LeadView(lead.getNumber(), lead.getId(), DistributorLead.api(lead.getKind()), DistributorLead.api(lead.getSource()),
                lead.getLeadCompany(), lead.getContactName(), lead.getEmail(), lead.getPhone(), lead.getCity(), lead.getCountry(),
                new InterestView(ProgrammeJson.strings(lead.getInterestCategories()), lead.getInterestUnits(),
                        DistributorLead.api(lead.getInterestFrequency())),
                lead.getMessage(), lead.getAssignedAt(), lead.getRespondBy(), DistributorLead.api(lead.getStatus()),
                lead.getRespondedAt(), DistributorLead.api(lead.getDeclineReason()), DistributorLead.api(lead.getLostReason()),
                lead.getReasonDetail(), reseller == null ? null : lead.getResellerId(),
                leadNotes.stream().map(n -> new NoteView(n.getId(), n.getCreatedAt(), n.getAuthorName(), n.getBody())).toList(),
                leadEvents.stream().map(e -> new EventView(e.getId(), e.getKind(), e.getOccurredAt(), e.getByName(), e.getReason(),
                        e.getDetail(), e.isLate() ? Boolean.TRUE : null)).toList(),
                isOverdue(lead, now), isDueSoon(lead, now),
                reseller == null ? null : new ResellerRef(reseller.getId(), reseller.getCompanyName(), reseller.getStatus().api()));
    }

    private List<AdminLeadView> adminViews(List<DistributorLead> list) {
        List<LeadView> views = views(list, false);
        Set<UUID> companyIds = new HashSet<>();
        list.forEach(l -> companyIds.add(l.getCompanyId()));
        Map<UUID, List<LeadEvent>> history = new HashMap<>();
        if (!list.isEmpty()) {
            events.findByLeadIdInOrderByOccurredAtAsc(list.stream().map(DistributorLead::getId).toList()).forEach(e -> {
                history.computeIfAbsent(e.getLeadId(), k -> new ArrayList<>()).add(e);
                if ("assigned".equals(e.getKind())) companyIds.add(e.getCompanyId());
            });
        }
        Map<UUID, CompanyRef> refs = companies.refs(companyIds);
        List<AdminLeadView> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            DistributorLead lead = list.get(i);
            out.add(new AdminLeadView(views.get(i), refs.get(lead.getCompanyId()),
                    assignments(lead, history.getOrDefault(lead.getId(), List.of()), refs)));
        }
        return out;
    }

    /**
     * Each distributor the lead was given to, oldest first, from its "assigned" events. The last one is the current
     * assignment: the lead's own deadline and status. An earlier one gets the deadline it had (assigned + the
     * response hours) and "declined" when that distributor declined before the next assignment, else "reassigned".
     */
    private List<AssignmentView> assignments(DistributorLead lead, List<LeadEvent> history, Map<UUID, CompanyRef> refs) {
        List<AssignmentView> out = new ArrayList<>();
        for (int i = 0; i < history.size(); i++) {
            LeadEvent assigned = history.get(i);
            if (!"assigned".equals(assigned.getKind())) continue;
            int next = i + 1;
            while (next < history.size() && !"assigned".equals(history.get(next).getKind())) next++;
            String name = refs.containsKey(assigned.getCompanyId()) ? refs.get(assigned.getCompanyId()).name() : null;
            if (next >= history.size()) {
                out.add(new AssignmentView(assigned.getCompanyId(), name, assigned.getOccurredAt(), lead.getRespondBy(),
                        DistributorLead.api(lead.getStatus())));
            } else {
                boolean declined = history.subList(i + 1, next).stream().anyMatch(e -> "declined".equals(e.getKind()));
                out.add(new AssignmentView(assigned.getCompanyId(), name, assigned.getOccurredAt(),
                        assigned.getOccurredAt().plus(Duration.ofHours(props.getLeadResponseHours())),
                        declined ? "declined" : "reassigned"));
            }
        }
        return out;
    }
}
