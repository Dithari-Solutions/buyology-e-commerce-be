package com.buyology.ecommerce.distributor.support;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.agreement.AgreementRepository;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import com.buyology.ecommerce.distributor.company.repository.DistributorMemberRepository;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.order.OrderDtos.PersonRef;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorShipmentRepository;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
import com.buyology.ecommerce.distributor.payment.repository.DistributorBankTransferRepository;
import com.buyology.ecommerce.distributor.payment.repository.DistributorPaymentIntentRepository;
import com.buyology.ecommerce.distributor.programme.ProgrammeAdminGuards;
import com.buyology.ecommerce.distributor.programme.ProgrammeCompanies;
import com.buyology.ecommerce.distributor.programme.ProgrammeInput;
import com.buyology.ecommerce.distributor.programme.ProgrammeMailer;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties;
import com.buyology.ecommerce.distributor.programme.StaffCaller;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFile;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFileService;
import com.buyology.ecommerce.distributor.programme.notice.ProgrammeNotices;
import com.buyology.ecommerce.distributor.support.SupportDtos.AdminTicketView;
import com.buyology.ecommerce.distributor.support.SupportDtos.AssigneeView;
import com.buyology.ecommerce.distributor.support.SupportDtos.EventView;
import com.buyology.ecommerce.distributor.support.SupportDtos.FileRef;
import com.buyology.ecommerce.distributor.support.SupportDtos.LinkInput;
import com.buyology.ecommerce.distributor.support.SupportDtos.LinkView;
import com.buyology.ecommerce.distributor.support.SupportDtos.MessageInput;
import com.buyology.ecommerce.distributor.support.SupportDtos.MessageView;
import com.buyology.ecommerce.distributor.support.SupportDtos.NewTicketInput;
import com.buyology.ecommerce.distributor.support.SupportDtos.ResolveInput;
import com.buyology.ecommerce.distributor.support.SupportDtos.ResponseView;
import com.buyology.ecommerce.distributor.support.SupportDtos.SupportCounts;
import com.buyology.ecommerce.distributor.support.SupportDtos.TicketView;
import com.buyology.ecommerce.distributor.support.SupportTicket.Category;
import com.buyology.ecommerce.distributor.support.SupportTicket.Priority;
import com.buyology.ecommerce.distributor.support.SupportTicket.Status;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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
import java.util.regex.Pattern;

/**
 * Support tickets between distributors and Dithari (the dashboard's {@code support/index.ts}): a thread with up to
 * three attachments per message, a response target by priority, and open → waiting on you → resolved → closed,
 * reopenable within the reopen window. Dithari's inbox replies, assigns and resolves.
 */
@Service
public class SupportService {

    public static final String PREFIX = "SUP";
    /** New tickets per company per hour: each one emails Dithari support, so a script cannot flood that inbox. */
    static final int HOURLY_TICKETS = 20;
    static final Pattern LINK_ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.:-]{0,63}$");
    private static final Set<String> LINK_KINDS = Set.of("order", "invoice", "shipment", "payment", "agreement");

    private final DistributorSupportTicketRepository tickets;
    private final SupportMessageRepository messages;
    private final SupportEventRepository events;
    private final ProgrammeFileService files;
    private final DistributorOrderRepository orders;
    private final DistributorInvoiceRepository invoices;
    private final DistributorShipmentRepository shipments;
    private final DistributorBankTransferRepository transfers;
    private final DistributorPaymentIntentRepository intents;
    private final AgreementRepository agreements;
    private final DistributorMemberRepository members;
    private final UserRepository users;
    private final UserRoleRepository userRoles;
    private final RolePermissionRepository rolePermissions;
    private final ProgrammeCompanies companies;
    private final DocumentNumbers numbers;
    private final ProgrammeProperties props;
    private final ProgrammeMailer mailer;
    private final ProgrammeNotices notices;
    private final DistributorAudit audit;
    private final StaffCaller staff;
    private final Clock clock;

    @Autowired
    public SupportService(DistributorSupportTicketRepository tickets, SupportMessageRepository messages, SupportEventRepository events,
                          ProgrammeFileService files, DistributorOrderRepository orders, DistributorInvoiceRepository invoices,
                          DistributorShipmentRepository shipments, DistributorBankTransferRepository transfers,
                          DistributorPaymentIntentRepository intents, AgreementRepository agreements,
                          DistributorMemberRepository members, UserRepository users, UserRoleRepository userRoles,
                          RolePermissionRepository rolePermissions, ProgrammeCompanies companies, DocumentNumbers numbers,
                          ProgrammeProperties props, ProgrammeMailer mailer, ProgrammeNotices notices, DistributorAudit audit,
                          StaffCaller staff) {
        this(tickets, messages, events, files, orders, invoices, shipments, transfers, intents, agreements, members, users,
                userRoles, rolePermissions, companies, numbers, props, mailer, notices, audit, staff, Clock.systemUTC());
    }

    SupportService(DistributorSupportTicketRepository tickets, SupportMessageRepository messages, SupportEventRepository events,
                   ProgrammeFileService files, DistributorOrderRepository orders, DistributorInvoiceRepository invoices,
                   DistributorShipmentRepository shipments, DistributorBankTransferRepository transfers,
                   DistributorPaymentIntentRepository intents, AgreementRepository agreements,
                   DistributorMemberRepository members, UserRepository users, UserRoleRepository userRoles,
                   RolePermissionRepository rolePermissions, ProgrammeCompanies companies, DocumentNumbers numbers,
                   ProgrammeProperties props, ProgrammeMailer mailer, ProgrammeNotices notices, DistributorAudit audit,
                   StaffCaller staff, Clock clock) {
        this.tickets = tickets;
        this.messages = messages;
        this.events = events;
        this.files = files;
        this.orders = orders;
        this.invoices = invoices;
        this.shipments = shipments;
        this.transfers = transfers;
        this.intents = intents;
        this.agreements = agreements;
        this.members = members;
        this.users = users;
        this.userRoles = userRoles;
        this.rolePermissions = rolePermissions;
        this.companies = companies;
        this.numbers = numbers;
        this.props = props;
        this.mailer = mailer;
        this.notices = notices;
        this.audit = audit;
        this.staff = staff;
        this.clock = clock;
    }

    // ── distributor ──────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<TicketView> list(UUID companyId, String status) {
        String wanted = status == null || status.isBlank() ? null : status.trim().toLowerCase(Locale.ROOT);
        return views(tickets.findByCompanyIdOrderByUpdatedAtDesc(companyId)).stream()
                .filter(t -> wanted == null || wanted.equals(t.status())).toList();
    }

    @Transactional(readOnly = true)
    public TicketView get(UUID companyId, String id) {
        return views(List.of(own(companyId, id))).get(0);
    }

    @Transactional(readOnly = true)
    public SupportCounts counts(UUID companyId) {
        long waiting = 0, open = 0, overdue = 0;
        for (TicketView ticket : views(tickets.findByCompanyIdOrderByUpdatedAtDesc(companyId))) {
            if ("waiting_on_you".equals(ticket.status())) waiting++;
            if ("open".equals(ticket.status())) open++;
            if (ticket.response().overdue()) overdue++;
        }
        return new SupportCounts(waiting, open, overdue);
    }

    @Transactional
    public TicketView create(DistributorPrincipal me, NewTicketInput input) {
        SupportTicket ticket = open(me, input, false);
        return get(me.companyId(), ticket.getNumber());
    }

    /**
     * Opens a ticket. {@code agreementRequest} is the agreement page's renewal or amendment request: the only way a
     * ticket gets an agreement link without the caller naming its own agreement number.
     */
    @Transactional
    public SupportTicket open(DistributorPrincipal me, NewTicketInput input, boolean agreementRequest) {
        if (input == null) throw DistributorException.invalid("subject", "Fill in the ticket");
        Category category = parse(Category.class, input.category(), "category");
        Priority priority = parse(Priority.class, input.priority(), "priority");
        String subject = ProgrammeInput.text(input.subject(), 5, 120, "subject");
        String body = ProgrammeInput.text(input.body(), 10, 4000, "body");
        List<UUID> attachmentIds = attachmentIds(input.attachments());
        LinkView link = input.link() == null ? null : link(me.companyId(), input.link(), agreementRequest);

        Instant now = clock.instant();
        if (tickets.countByCompanyIdAndCreatedAtAfter(me.companyId(), now.minus(Duration.ofHours(1))) >= HOURLY_TICKETS) {
            throw new DistributorException(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS, "rate_limited",
                    "Too many tickets opened in the last hour. Add to an open ticket, or try again later.");
        }
        SupportTicket ticket = new SupportTicket();
        ticket.setNumber(numbers.next(PREFIX));
        ticket.setCompanyId(me.companyId());
        ticket.setCreatedByMemberId(me.memberId());
        ticket.setCreatedByName(me.name());
        ticket.setCategory(category);
        ticket.setPriority(priority);
        ticket.setSubject(subject);
        if (link != null) {
            ticket.setLinkKind(link.kind());
            ticket.setLinkRef(link.id());
        }
        ticket.setStatus(Status.OPEN);
        ticket.setCreatedAt(now);
        ticket.setUpdatedAt(now);
        SupportTicket saved = tickets.saveAndFlush(ticket);
        SupportMessage message = messages.saveAndFlush(new SupportMessage(saved.getId(), SupportMessage.DISTRIBUTOR, me.memberId(),
                me.userId(), me.name(), body, now));
        files.attach(me.companyId(), attachmentIds, ProgrammeFile.Purpose.SUPPORT_ATTACHMENT, ProgrammeFile.OWNER_SUPPORT_MESSAGE,
                message.getId());
        events.save(new SupportEvent(saved.getId(), "open", now, me.name()));
        audit.success("DISTRIBUTOR_TICKET_CREATE", "DistributorSupportTicket", saved.getNumber(), "companyId", me.companyId(),
                "category", category.name(), "priority", priority.name(), "attachments", attachmentIds.size());
        mailer.staffTicket(companies.get(me.companyId()).getName(), saved.getNumber(), subject, priority.name().toLowerCase(Locale.ROOT),
                false, null);
        return saved;
    }

    /** The distributor answers: the ticket goes back to Dithari. */
    @Transactional
    public TicketView reply(DistributorPrincipal me, String id, MessageInput input) {
        String body = messageBody(input);
        List<UUID> attachmentIds = attachmentIds(input.attachments());
        SupportTicket ticket = own(me.companyId(), id);
        Instant now = clock.instant();
        normalize(ticket, now);
        if (ticket.getStatus() == Status.CLOSED) throw DistributorException.conflict("ticket_closed", "This ticket is closed");
        if (ticket.getStatus() == Status.RESOLVED) throw DistributorException.conflict("ticket_resolved", "Reopen the ticket to reply");
        addMessage(ticket, me, body, attachmentIds, now);
        if (ticket.getStatus() != Status.OPEN) {
            ticket.setStatus(Status.OPEN);
            events.save(new SupportEvent(ticket.getId(), "open", now, me.name()));
        }
        ticket.setUpdatedAt(now);
        tickets.save(ticket);
        audit.success("DISTRIBUTOR_TICKET_REPLY", "DistributorSupportTicket", ticket.getNumber(), "attachments", attachmentIds.size());
        mailer.staffTicket(companies.get(me.companyId()).getName(), ticket.getNumber(), ticket.getSubject(),
                ticket.getPriority().name().toLowerCase(Locale.ROOT), true, null);
        return get(me.companyId(), ticket.getNumber());
    }

    /** Reopens a resolved ticket within the reopen window, with a message. */
    @Transactional
    public TicketView reopen(DistributorPrincipal me, String id, MessageInput input) {
        String body = messageBody(input);
        List<UUID> attachmentIds = attachmentIds(input.attachments());
        SupportTicket ticket = own(me.companyId(), id);
        Instant now = clock.instant();
        normalize(ticket, now);
        if (ticket.getStatus() == Status.CLOSED) {
            throw DistributorException.conflict("ticket_reopen_window", "The reopen window has passed. Open a new ticket.");
        }
        if (ticket.getStatus() != Status.RESOLVED) throw DistributorException.conflict("final_status", "Only a resolved ticket can be reopened");
        addMessage(ticket, me, body, attachmentIds, now);
        ticket.setStatus(Status.OPEN);
        ticket.setResolvedAt(null);
        ticket.setUpdatedAt(now);
        tickets.save(ticket);
        events.save(new SupportEvent(ticket.getId(), "open", now, me.name()));
        audit.success("DISTRIBUTOR_TICKET_REOPEN", "DistributorSupportTicket", ticket.getNumber());
        mailer.staffTicket(companies.get(me.companyId()).getName(), ticket.getNumber(), ticket.getSubject(),
                ticket.getPriority().name().toLowerCase(Locale.ROOT), true, null);
        return get(me.companyId(), ticket.getNumber());
    }

    /** The distributor closes a ticket it no longer needs. */
    @Transactional
    public TicketView close(DistributorPrincipal me, String id) {
        SupportTicket ticket = own(me.companyId(), id);
        Instant now = clock.instant();
        normalize(ticket, now);
        if (ticket.getStatus() == Status.CLOSED) throw DistributorException.conflict("final_status", "This ticket is already closed");
        ticket.setStatus(Status.CLOSED);
        ticket.setClosedAt(now);
        ticket.setUpdatedAt(now);
        tickets.save(ticket);
        events.save(new SupportEvent(ticket.getId(), "closed", now, me.name()));
        audit.success("DISTRIBUTOR_TICKET_CLOSE", "DistributorSupportTicket", ticket.getNumber());
        return get(me.companyId(), ticket.getNumber());
    }

    @Transactional(readOnly = true)
    public SignedUrlView attachmentUrl(UUID companyId, String id, UUID fileId) {
        SupportTicket ticket = own(companyId, id);
        return files.url(companyId, fileId, ProgrammeFile.OWNER_SUPPORT_MESSAGE, messageIds(ticket));
    }

    // ── Dithari ──────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AdminTicketView> adminList(String status, UUID companyId, String priority, String assignee, Boolean overdueOnly,
                                           String q) {
        Status wanted = status == null || status.isBlank() ? null : parse(Status.class, status, "status");
        Priority wantedPriority = priority == null || priority.isBlank() ? null : parse(Priority.class, priority, "priority");
        UUID me = staff.userId();
        String needle = q == null || q.isBlank() ? null : q.trim().toLowerCase(Locale.ROOT);
        List<SupportTicket> found = new ArrayList<>();
        for (SupportTicket ticket : tickets.findForAdmin(companyId, null, wantedPriority)) {
            if (assignee != null && !assignee.isBlank()) {
                String a = assignee.trim().toLowerCase(Locale.ROOT);
                if (a.equals("me") && !java.util.Objects.equals(ticket.getAssigneeUserId(), me)) continue;
                if (a.equals("unassigned") && ticket.getAssigneeUserId() != null) continue;
                UUID specific = ProgrammeInput.uuid(a);
                if (!a.equals("me") && !a.equals("unassigned") && (specific == null || !specific.equals(ticket.getAssigneeUserId()))) continue;
            }
            if (needle != null && !ticket.getNumber().toLowerCase(Locale.ROOT).contains(needle)
                    && !ticket.getSubject().toLowerCase(Locale.ROOT).contains(needle)) continue;
            found.add(ticket);
        }
        List<AdminTicketView> out = new ArrayList<>();
        for (AdminTicketView view : adminViews(found)) {
            if (wanted != null && !wanted.api().equals(view.ticket().status())) continue;
            if (Boolean.TRUE.equals(overdueOnly) && !view.ticket().response().overdue()) continue;
            out.add(view);
            if (out.size() >= 500) break;
        }
        return out;
    }

    @Transactional(readOnly = true)
    public AdminTicketView adminGet(String id) {
        return adminViews(List.of(any(id))).get(0);
    }

    /** Dithari replies, which asks the distributor for something ("waiting on you"). */
    @Transactional
    public AdminTicketView staffReply(String id, MessageInput input) {
        String body = input == null || input.body() == null ? "" : input.body().trim();
        if (body.length() < 2) throw DistributorException.badRequest("message_required", "Write a reply");
        if (body.length() > 4000) throw DistributorException.invalid("body", "Keep the reply under 4,000 characters");
        List<UUID> attachmentIds = attachmentIds(input.attachments());
        SupportTicket ticket = any(id);
        Instant now = clock.instant();
        normalize(ticket, now);
        if (ticket.getStatus() == Status.CLOSED || ticket.getStatus() == Status.RESOLVED) {
            throw DistributorException.conflict("final_status", "This ticket is resolved or closed");
        }
        SupportMessage message = messages.saveAndFlush(new SupportMessage(ticket.getId(), SupportMessage.DITHARI, null, staff.userId(),
                staff.displayName(), body, now));
        files.attach(ticket.getCompanyId(), attachmentIds, ProgrammeFile.Purpose.SUPPORT_ATTACHMENT,
                ProgrammeFile.OWNER_SUPPORT_MESSAGE, message.getId());
        ticket.setStatus(Status.WAITING_ON_YOU);
        ticket.setUpdatedAt(now);
        tickets.save(ticket);
        events.save(new SupportEvent(ticket.getId(), "waiting_on_you", now, StaffCaller.DITHARI_LOWER));
        audit.success("DISTRIBUTOR_TICKET_STAFF_REPLY", "DistributorSupportTicket", ticket.getNumber(), "attachments", attachmentIds.size());
        announce(ticket);
        return adminGet(ticket.getNumber());
    }

    /** Dithari resolves the ticket, with an optional last message. */
    @Transactional
    public AdminTicketView resolve(String id, ResolveInput input) {
        String body = input == null ? null : ProgrammeInput.optional(input.body(), 4000, "body");
        SupportTicket ticket = any(id);
        Instant now = clock.instant();
        normalize(ticket, now);
        if (ticket.getStatus() == Status.CLOSED || ticket.getStatus() == Status.RESOLVED) {
            throw DistributorException.conflict("final_status", "This ticket is resolved or closed");
        }
        if (body != null) {
            messages.save(new SupportMessage(ticket.getId(), SupportMessage.DITHARI, null, staff.userId(), staff.displayName(), body, now));
        }
        ticket.setStatus(Status.RESOLVED);
        ticket.setResolvedAt(now);
        ticket.setUpdatedAt(now);
        tickets.save(ticket);
        events.save(new SupportEvent(ticket.getId(), "resolved", now, StaffCaller.DITHARI_LOWER));
        audit.success("DISTRIBUTOR_TICKET_RESOLVE", "DistributorSupportTicket", ticket.getNumber());
        announce(ticket);
        return adminGet(ticket.getNumber());
    }

    @Transactional
    public AdminTicketView assign(String id, UUID assigneeUserId) {
        SupportTicket ticket = any(id);
        if (assigneeUserId == null) {
            ticket.setAssigneeUserId(null);
            ticket.setAssigneeName(null);
        } else {
            Users user = users.findById(assigneeUserId)
                    .orElseThrow(() -> DistributorException.badRequest("assignee_invalid", "That staff member was not found"));
            if (user.getUserType() != Users.UserType.ADMIN || members.findByUserId(assigneeUserId).isPresent()) {
                throw DistributorException.badRequest("assignee_invalid", "Assign the ticket to a member of Dithari staff");
            }
            ticket.setAssigneeUserId(user.getId());
            ticket.setAssigneeName(StaffCaller.nameOf(user));
        }
        tickets.save(ticket);
        audit.success("DISTRIBUTOR_TICKET_ASSIGN", "DistributorSupportTicket", ticket.getNumber(), "assignee", assigneeUserId);
        return adminGet(ticket.getNumber());
    }

    /** Staff who can take tickets: holders of a role with distributor:support, and superadmins. */
    @Transactional(readOnly = true)
    public List<AssigneeView> assignees() {
        Set<UUID> roleIds = new HashSet<>();
        for (Object[] row : rolePermissions.findAllRoleIdToPermissionCode()) {
            if (ProgrammeAdminGuards.SUPPORT.equals(row[1])) roleIds.add((UUID) row[0]);
        }
        Set<UUID> userIds = new LinkedHashSet<>(userRoles.findUserIdsByRoleName("SUPERADMIN"));
        for (UUID roleId : roleIds) userRoles.findByIdRoleId(roleId).forEach(ur -> userIds.add(ur.getId().getUserId()));
        List<AssigneeView> out = new ArrayList<>();
        for (Users user : users.findAllById(userIds)) {
            if (user.getUserType() != Users.UserType.ADMIN || members.findByUserId(user.getId()).isPresent()) continue;
            out.add(new AssigneeView(user.getId(), StaffCaller.nameOf(user)));
        }
        out.sort(java.util.Comparator.comparing(AssigneeView::name, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    @Transactional(readOnly = true)
    public SignedUrlView adminAttachmentUrl(String id, UUID fileId) {
        SupportTicket ticket = any(id);
        return files.url(ticket.getCompanyId(), fileId, ProgrammeFile.OWNER_SUPPORT_MESSAGE, messageIds(ticket));
    }

    // ── jobs ─────────────────────────────────────────────────────────────────────

    /** Closes resolved tickets whose reopen window has passed, and tells support staff about breached targets. */
    @Transactional
    public int sweep() {
        Instant now = clock.instant();
        int changed = 0;
        Duration window = Duration.ofDays(props.getSupportReopenDays());
        for (SupportTicket ticket : tickets.findByStatusAndResolvedAtBefore(Status.RESOLVED, now.minus(window))) {
            if (normalize(ticket, now)) {
                tickets.save(ticket);
                changed++;
            }
        }
        List<SupportTicket> open = tickets.findByStatusIn(EnumSet.of(Status.OPEN));
        if (!open.isEmpty()) {
            Map<UUID, List<SupportMessage>> thread = threads(open);
            Map<UUID, CompanyRef> refs = companies.refs(open.stream().map(SupportTicket::getCompanyId).toList());
            for (SupportTicket ticket : open) {
                ResponseView response = response(ticket, thread.getOrDefault(ticket.getId(), List.of()), now);
                if (!response.overdue() || response.dueAt().equals(ticket.getOverdueNotifiedFor())) continue;
                ticket.setOverdueNotifiedFor(response.dueAt());
                tickets.save(ticket);
                CompanyRef company = refs.get(ticket.getCompanyId());
                mailer.staffTicketOverdue(company == null ? "" : company.name(), ticket.getNumber(), ticket.getSubject(),
                        ticket.getPriority().name().toLowerCase(Locale.ROOT), response.hours());
                changed++;
            }
        }
        return changed;
    }

    // ── rules ────────────────────────────────────────────────────────────────────

    /** A resolved ticket closes by itself after the reopen window. Returns true when it changed. */
    boolean normalize(SupportTicket ticket, Instant now) {
        if (ticket.getStatus() != Status.RESOLVED || ticket.getResolvedAt() == null) return false;
        Instant closesAt = ticket.getResolvedAt().plus(Duration.ofDays(props.getSupportReopenDays()));
        if (now.isBefore(closesAt)) return false;
        ticket.setStatus(Status.CLOSED);
        ticket.setClosedAt(closesAt);
        events.save(new SupportEvent(ticket.getId(), "closed", closesAt, StaffCaller.DITHARI_LOWER));
        return true;
    }

    /** Dithari's response target: due from the distributor's first unanswered message while the ticket is open. */
    ResponseView response(SupportTicket ticket, List<SupportMessage> thread, Instant now) {
        Map<ProgrammeProperties.Priority, Integer> hoursBy = props.supportHours();
        int hours = hoursBy.get(ProgrammeProperties.Priority.valueOf(ticket.getPriority().name()));
        Double firstResponseHours = null;
        int lastDithari = -1;
        for (int i = 0; i < thread.size(); i++) {
            SupportMessage m = thread.get(i);
            if (SupportMessage.DITHARI.equals(m.getSender())) {
                if (firstResponseHours == null) {
                    double h = Duration.between(ticket.getCreatedAt(), m.getCreatedAt()).toMillis() / 3_600_000.0;
                    firstResponseHours = Math.round(h * 10) / 10.0;
                }
                lastDithari = i;
            }
        }
        Instant dueAt = null;
        if (ticket.getStatus() == Status.OPEN) {
            Instant since = ticket.getUpdatedAt();
            for (int i = lastDithari + 1; i < thread.size(); i++) {
                if (SupportMessage.DISTRIBUTOR.equals(thread.get(i).getSender())) {
                    since = thread.get(i).getCreatedAt();
                    break;
                }
            }
            dueAt = since.plus(Duration.ofHours(hours));
        }
        return new ResponseView(hours, dueAt, dueAt != null && now.isAfter(dueAt), firstResponseHours);
    }

    private LinkView link(UUID companyId, LinkInput input, boolean agreementRequest) {
        String kind = input.kind() == null ? "" : input.kind().trim().toLowerCase(Locale.ROOT);
        String ref = input.id() == null ? "" : input.id().trim();
        if (!LINK_KINDS.contains(kind)) throw DistributorException.invalid("link.kind", "Choose what the ticket is about");
        if (!LINK_ID.matcher(ref).matches()) throw DistributorException.invalid("link.id", "That reference is not valid");
        boolean exists = switch (kind) {
            case "order" -> ProgrammeInput.uuid(ref) != null
                    ? orders.findByIdAndCompanyId(ProgrammeInput.uuid(ref), companyId).isPresent()
                    : orders.findByNumberAndCompanyId(ref.toUpperCase(Locale.ROOT), companyId).isPresent();
            case "invoice" -> ProgrammeInput.uuid(ref) != null
                    ? invoices.findByIdAndCompanyId(ProgrammeInput.uuid(ref), companyId).isPresent()
                    : invoices.findByNumberAndCompanyId(ref.toUpperCase(Locale.ROOT), companyId).isPresent();
            case "shipment" -> {
                UUID shipmentId = ProgrammeInput.uuid(ref);
                yield shipmentId != null && shipments.findById(shipmentId)
                        .map(s -> orders.findByIdAndCompanyId(s.getOrderId(), companyId).isPresent()).orElse(false);
            }
            case "payment" -> ref.startsWith("pi_")
                    ? intents.findByStripePaymentIntentIdAndCompanyId(ref, companyId).isPresent()
                    : transfers.findByNumberAndCompanyId(ref.toUpperCase(Locale.ROOT), companyId).isPresent();
            case "agreement" -> agreements.findByCompanyId(companyId).map(a -> a.getNumber().equalsIgnoreCase(ref)).orElse(false);
            default -> false;
        };
        if (!exists && !(agreementRequest && kind.equals("agreement"))) {
            throw DistributorException.notFound("link_not_found", "The linked record was not found");
        }
        return new LinkView(kind, kind.equals("order") || kind.equals("invoice") || (kind.equals("payment") && !ref.startsWith("pi_"))
                ? ref.toUpperCase(Locale.ROOT) : ref);
    }

    private void addMessage(SupportTicket ticket, DistributorPrincipal me, String body, List<UUID> attachmentIds, Instant now) {
        SupportMessage message = messages.saveAndFlush(new SupportMessage(ticket.getId(), SupportMessage.DISTRIBUTOR, me.memberId(),
                me.userId(), me.name(), body, now));
        files.attach(me.companyId(), attachmentIds, ProgrammeFile.Purpose.SUPPORT_ATTACHMENT, ProgrammeFile.OWNER_SUPPORT_MESSAGE,
                message.getId());
    }

    private void announce(SupportTicket ticket) {
        String status = ticket.getStatus().api();
        mailer.ticketUpdated(ticket.getCompanyId(), ticket.getCreatedByMemberId(), ticket.getNumber(), ticket.getSubject(), status);
        notices.publish(ticket.getCompanyId(), Set.of(Role.OWNER), Set.of(ticket.getCreatedByMemberId()), "support_updated",
                ProgrammeNotices.params("ticketId", ticket.getNumber(), "subject", ticket.getSubject(), "status", status),
                "/support/" + ticket.getNumber());
    }

    private static String messageBody(MessageInput input) {
        String body = input == null || input.body() == null ? "" : input.body().trim();
        if (body.length() < 2 || body.length() > 4000) throw DistributorException.invalid("body", "Write a message (2 to 4,000 characters)");
        return body;
    }

    private static List<UUID> attachmentIds(List<FileRef> refs) {
        List<UUID> out = new ArrayList<>();
        if (refs == null) return out;
        for (FileRef ref : refs) {
            if (ref == null || ref.id() == null) throw DistributorException.badRequest("file_invalid", "An attachment is missing its file");
            out.add(ref.id());
        }
        if (out.size() > ProgrammeProperties.SUPPORT_MAX_ATTACHMENTS) {
            throw DistributorException.badRequest("proof_too_many", "Attach at most " + ProgrammeProperties.SUPPORT_MAX_ATTACHMENTS + " files");
        }
        return out;
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value, String field) {
        try {
            return Enum.valueOf(type, value == null ? "" : value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw DistributorException.invalid(field, "Unknown " + field);
        }
    }

    private SupportTicket find(String id) {
        if (id == null || id.isBlank()) return null;
        UUID uuid = ProgrammeInput.uuid(id);
        if (uuid != null) return tickets.findById(uuid).orElse(null);
        return tickets.findByNumber(id.trim().toUpperCase(Locale.ROOT)).orElse(null);
    }

    private SupportTicket own(UUID companyId, String id) {
        SupportTicket ticket = find(id);
        if (ticket == null || !ticket.getCompanyId().equals(companyId)) throw DistributorException.notFound();
        return ticket;
    }

    private SupportTicket any(String id) {
        SupportTicket ticket = find(id);
        if (ticket == null) throw DistributorException.notFound();
        return ticket;
    }

    private List<UUID> messageIds(SupportTicket ticket) {
        return messages.findByTicketIdInOrderByCreatedAtAsc(List.of(ticket.getId())).stream().map(SupportMessage::getId).toList();
    }

    private Map<UUID, List<SupportMessage>> threads(Collection<SupportTicket> list) {
        Map<UUID, List<SupportMessage>> out = new HashMap<>();
        if (list.isEmpty()) return out;
        messages.findByTicketIdInOrderByCreatedAtAsc(list.stream().map(SupportTicket::getId).toList())
                .forEach(m -> out.computeIfAbsent(m.getTicketId(), k -> new ArrayList<>()).add(m));
        return out;
    }

    // ── views ────────────────────────────────────────────────────────────────────

    private List<TicketView> views(List<SupportTicket> list) {
        if (list.isEmpty()) return List.of();
        Instant now = clock.instant();
        Map<UUID, List<SupportMessage>> thread = threads(list);
        List<UUID> allMessageIds = new ArrayList<>();
        thread.values().forEach(ms -> ms.forEach(m -> allMessageIds.add(m.getId())));
        Map<UUID, List<StoredFileView>> attachments = files.viewsByOwner(ProgrammeFile.OWNER_SUPPORT_MESSAGE, allMessageIds);
        Map<UUID, List<EventView>> history = new HashMap<>();
        events.findByTicketIdInOrderByOccurredAtAsc(list.stream().map(SupportTicket::getId).toList()).forEach(e ->
                history.computeIfAbsent(e.getTicketId(), k -> new ArrayList<>()).add(new EventView(e.getStatus(), e.getOccurredAt(), e.getByName())));
        Duration window = Duration.ofDays(props.getSupportReopenDays());
        List<TicketView> out = new ArrayList<>();
        for (SupportTicket t : list) {
            List<SupportMessage> ms = thread.getOrDefault(t.getId(), List.of());
            String status = t.getStatus().api();
            Instant closedAt = t.getClosedAt();
            List<EventView> timeline = new ArrayList<>(history.getOrDefault(t.getId(), List.of()));
            // Shown as the job will store it: a resolved ticket past its window reads as closed already.
            if (t.getStatus() == Status.RESOLVED && t.getResolvedAt() != null && !now.isBefore(t.getResolvedAt().plus(window))) {
                status = "closed";
                closedAt = t.getResolvedAt().plus(window);
                timeline.add(new EventView("closed", closedAt, StaffCaller.DITHARI_LOWER));
            }
            ResponseView response = response(t, ms, now);
            Instant reopenUntil = "resolved".equals(status) && t.getResolvedAt() != null ? t.getResolvedAt().plus(window) : null;
            out.add(new TicketView(t.getNumber(), t.getId(), t.getCreatedAt(), t.getUpdatedAt(),
                    new PersonRef(t.getCreatedByMemberId(), t.getCreatedByName()), t.getCategory().name().toLowerCase(Locale.ROOT),
                    t.getPriority().name().toLowerCase(Locale.ROOT), t.getSubject(),
                    t.getLinkKind() == null ? null : new LinkView(t.getLinkKind(), t.getLinkRef()), status,
                    ms.stream().map(m -> new MessageView(m.getId(), m.getCreatedAt(), m.getSender(), m.getAuthorName(), m.getBody(),
                            attachments.getOrDefault(m.getId(), List.of()))).toList(),
                    timeline, t.getResolvedAt(), closedAt, response, reopenUntil));
        }
        return out;
    }

    private List<AdminTicketView> adminViews(List<SupportTicket> list) {
        List<TicketView> views = views(list);
        Map<UUID, CompanyRef> refs = companies.refs(list.stream().map(SupportTicket::getCompanyId).toList());
        List<AdminTicketView> out = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            SupportTicket t = list.get(i);
            out.add(new AdminTicketView(views.get(i), refs.get(t.getCompanyId()),
                    t.getAssigneeUserId() == null ? null : new AssigneeView(t.getAssigneeUserId(), t.getAssigneeName())));
        }
        return out;
    }
}
