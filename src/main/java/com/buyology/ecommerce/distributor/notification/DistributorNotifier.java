package com.buyology.ecommerce.distributor.notification;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorMemberRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * In-app notifications per member, and each member's email choices per event.
 *
 * <p>Every distributor event that emails the team goes through {@link #fanOut}: it writes one feed entry per
 * recipient member (in-app is always on) and returns the email addresses of the recipients who did not turn
 * that event's email off. The feed entry is written in the caller's transaction, so a rolled-back change leaves
 * no notification behind; the email itself is sent after commit by the mailer, as before.
 */
@Service
public class DistributorNotifier {

    private static final Logger log = LoggerFactory.getLogger(DistributorNotifier.class);
    private static final int MAX_FEED = 100;
    static final Duration KEEP = Duration.ofDays(180);

    // Event names, in the dashboard's NotificationEvent spelling.
    public static final String ORDER_PLACED = "order_placed";
    public static final String ORDER_PAID = "order_paid";
    public static final String ORDER_SHIPPED = "order_shipped";
    public static final String ORDER_DELIVERED = "order_delivered";
    public static final String ORDER_CANCELLED = "order_cancelled";
    public static final String ORDER_PAYMENT_REMINDER = "order_payment_reminder";
    public static final String APPROVAL_REQUESTED = "approval_requested";
    public static final String APPROVAL_APPROVED = "approval_approved";
    public static final String APPROVAL_REJECTED = "approval_rejected";
    public static final String BANK_TRANSFER_SUBMITTED = "bank_transfer_submitted";
    public static final String BANK_TRANSFER_APPROVED = "bank_transfer_approved";
    public static final String BANK_TRANSFER_REJECTED = "bank_transfer_rejected";
    public static final String ALLOCATION_CREATED = "allocation_created";
    public static final String QUOTE_UPDATED = "quote_updated";
    public static final String RMA_UPDATED = "rma_updated";
    public static final String CREDIT_NOTE_ISSUED = "credit_note_issued";
    public static final String STORE_ORDER_RECEIVED = "store_order_received";

    /**
     * Every event the preferences page lists: the dashboard's NotificationEvent values plus the backend's
     * additions. Events another area emits later only need adding here.
     */
    public static final List<String> EVENTS = List.of(
            ORDER_PLACED, ORDER_PAID, ORDER_SHIPPED, ORDER_DELIVERED, ORDER_CANCELLED, ORDER_PAYMENT_REMINDER,
            "invoice_issued", "invoice_due_soon", "invoice_overdue",
            QUOTE_UPDATED, RMA_UPDATED, "back_in_stock",
            BANK_TRANSFER_SUBMITTED, BANK_TRANSFER_APPROVED, BANK_TRANSFER_REJECTED, "card_payment_succeeded",
            CREDIT_NOTE_ISSUED,
            "rebate_settled", "mdf_request_decided", "mdf_claim_decided", "document_reviewed", "document_expiry",
            "support_updated",
            APPROVAL_REQUESTED, APPROVAL_APPROVED, APPROVAL_REJECTED, ALLOCATION_CREATED,
            "lead_assigned", "lead_due_soon", "lead_overdue", "sell_out_due", "sell_out_overdue", "sell_out_accepted",
            "sell_out_correction", "reseller_joined",
            STORE_ORDER_RECEIVED);

    public record NotificationView(UUID id, String event, Map<String, Object> params, String href, Instant createdAt,
                                   Instant readAt) {}

    public record FeedView(List<NotificationView> items, long unreadCount) {}

    public record UnreadView(long unreadCount) {}

    public record ReadAllView(long unreadCount, int updated) {}

    public record EmailAddress(String address) {}

    public record Whatsapp(String number, boolean optIn) {}

    public record Channels(boolean email, boolean whatsapp) {}

    public record PrefsView(EmailAddress email, Whatsapp whatsapp, Map<String, Channels> events) {}

    public record ChannelInput(Boolean email, Boolean whatsapp) {}

    public record PrefsInput(Map<String, ChannelInput> events) {}

    private final DistributorNotificationRepository notifications;
    private final DistributorNotificationPrefRepository prefs;
    private final DistributorMemberRepository members;
    private final ObjectMapper objectMapper;
    private final com.buyology.ecommerce.distributor.common.DistributorAudit audit;

    public DistributorNotifier(DistributorNotificationRepository notifications, DistributorNotificationPrefRepository prefs,
                               DistributorMemberRepository members, ObjectMapper objectMapper,
                               com.buyology.ecommerce.distributor.common.DistributorAudit audit) {
        this.notifications = notifications;
        this.prefs = prefs;
        this.members = members;
        this.objectMapper = objectMapper;
        this.audit = audit;
    }

    // ── recipients and fan-out ──────────────────────────────────────────────────

    /** Active members of the company with any of {@code roles}, plus {@code extra} members (when active there). */
    public Set<UUID> team(UUID companyId, Collection<UUID> extra, DistributorMember.Role... roles) {
        Set<UUID> out = new LinkedHashSet<>();
        if (companyId == null) return out;
        if (roles.length > 0) {
            members.findByCompanyIdAndStatusAndRoleIn(companyId, DistributorMember.Status.ACTIVE, Arrays.asList(roles))
                    .forEach(member -> out.add(member.getId()));
        }
        if (extra != null) {
            for (UUID memberId : extra) {
                if (memberId == null || out.contains(memberId)) continue;
                members.findByIdAndCompanyId(memberId, companyId)
                        .filter(member -> member.getStatus() == DistributorMember.Status.ACTIVE)
                        .ifPresent(member -> out.add(member.getId()));
            }
        }
        return out;
    }

    public Set<UUID> team(UUID companyId, UUID extra, DistributorMember.Role... roles) {
        return team(companyId, extra == null ? List.of() : List.of(extra), roles);
    }

    /**
     * Writes a feed entry for each member and returns the email addresses of those who keep this event's email.
     * Never throws: a notification must not undo the change it reports.
     */
    public Set<String> fanOut(UUID companyId, String event, Map<String, ?> params, String href, Collection<UUID> memberIds) {
        Set<String> emails = new LinkedHashSet<>();
        if (memberIds == null || memberIds.isEmpty()) return emails;
        try {
            List<DistributorMember> recipients = members.findByIdIn(memberIds).stream()
                    .filter(m -> Objects.equals(m.getCompanyId(), companyId))
                    .filter(m -> m.getStatus() == DistributorMember.Status.ACTIVE).toList();
            if (recipients.isEmpty()) return emails;
            String json = objectMapper.writeValueAsString(clean(params));
            Instant now = Instant.now();
            List<DistributorNotification> rows = new ArrayList<>();
            for (DistributorMember member : recipients) {
                DistributorNotification row = new DistributorNotification();
                row.setCompanyId(companyId);
                row.setMemberId(member.getId());
                row.setEvent(event);
                row.setParamsJson(json);
                row.setHref(cut(href == null ? "/" : href, 300));
                row.setCreatedAt(now);
                rows.add(row);
            }
            notifications.saveAll(rows);
            Set<UUID> optedOut = prefs.findByEventAndMemberIdIn(event, recipients.stream().map(DistributorMember::getId).toList())
                    .stream().filter(pref -> !pref.isEmail()).map(DistributorNotificationPref::getMemberId)
                    .collect(Collectors.toSet());
            recipients.stream().filter(m -> !optedOut.contains(m.getId())).map(DistributorMember::getEmail)
                    .filter(e -> e != null && !e.isBlank()).forEach(emails::add);
        } catch (Exception e) {
            log.warn("[DISTRIBUTOR] could not record {} notifications: {}", event, e.toString());
        }
        return emails;
    }

    /**
     * The same for an event published after its change committed (no transaction is running then): the members of
     * the company holding any of {@code roles}, plus {@code memberIds}, in a transaction of its own. This is what
     * the programme's {@code DistributorNotice} is delivered through ({@link ProgrammeNoticeFeed}).
     *
     * @return the addresses of the recipients who keep this event's email
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public Set<String> deliver(UUID companyId, Collection<DistributorMember.Role> roles, Collection<UUID> memberIds,
                               String event, Map<String, ?> params, String href) {
        DistributorMember.Role[] wanted = roles == null ? new DistributorMember.Role[0] : roles.toArray(new DistributorMember.Role[0]);
        return fanOut(companyId, event, params, href, team(companyId, memberIds, wanted));
    }

    /**
     * The addresses among {@code addresses} that keep {@code event}'s email, for a mailer that picks its own
     * recipients (the programme's): a member of the company who turned that event's email off is left out, and an
     * address that belongs to no member of the company is kept. Order is kept. Never throws: on a failed read
     * every address is kept, as before preferences existed.
     */
    @Transactional(readOnly = true)
    public Set<String> keepingEmail(UUID companyId, String event, Collection<String> addresses) {
        Set<String> out = new LinkedHashSet<>();
        if (addresses != null) addresses.stream().filter(a -> a != null && !a.isBlank()).forEach(out::add);
        if (companyId == null || event == null || out.isEmpty()) return out;
        try {
            Map<String, UUID> memberByEmail = new java.util.HashMap<>();
            for (DistributorMember member : members.findByCompanyIdOrderByCreatedAtAsc(companyId)) {
                if (member.getEmail() != null) memberByEmail.put(normalise(member.getEmail()), member.getId());
            }
            Map<UUID, String> addressByMember = new java.util.HashMap<>();
            for (String address : out) {
                UUID memberId = memberByEmail.get(normalise(address));
                if (memberId != null) addressByMember.put(memberId, address);
            }
            if (addressByMember.isEmpty()) return out;
            prefs.findByEventAndMemberIdIn(event, addressByMember.keySet()).stream()
                    .filter(pref -> !pref.isEmail())
                    .map(pref -> addressByMember.get(pref.getMemberId()))
                    .forEach(out::remove);
        } catch (Exception e) {
            log.warn("[DISTRIBUTOR] could not read email preferences for {}: {}", event, e.toString());
        }
        return out;
    }

    private static String normalise(String email) {
        return email.trim().toLowerCase(java.util.Locale.ROOT);
    }

    /** The values as the dashboard reads them: strings and numbers only, nulls left out. */
    private static Map<String, Object> clean(Map<String, ?> params) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (params == null) return out;
        params.forEach((key, value) -> {
            if (value == null) return;
            if (value instanceof Number number) {
                out.put(key, number instanceof BigDecimal decimal ? decimal.stripTrailingZeros() : number);
            } else {
                out.put(key, cut(String.valueOf(value), 200));
            }
        });
        return out;
    }

    /** Shorthand for parameter maps: {@code params("orderId", "DO-…", "total", 12.5)}; null values are dropped. */
    public static Map<String, Object> params(Object... pairs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (pairs[i + 1] != null) out.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return out;
    }

    // ── the feed ────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public FeedView feed(DistributorPrincipal principal, boolean unreadOnly, int limit, Instant before) {
        int size = limit <= 0 ? 50 : Math.min(limit, MAX_FEED);
        List<NotificationView> items = notifications.feed(principal.memberId(), unreadOnly,
                        before == null ? Instant.now().plusSeconds(60) : before, PageRequest.of(0, size)).stream()
                .map(this::view).toList();
        return new FeedView(items, notifications.countByMemberIdAndReadAtIsNull(principal.memberId()));
    }

    @Transactional(readOnly = true)
    public UnreadView unread(DistributorPrincipal principal) {
        return new UnreadView(notifications.countByMemberIdAndReadAtIsNull(principal.memberId()));
    }

    @Transactional
    public NotificationView markRead(DistributorPrincipal principal, UUID id) {
        DistributorNotification row = notifications.findByIdAndMemberId(id, principal.memberId())
                .orElseThrow(DistributorException::notFound);
        if (row.getReadAt() == null) {
            row.setReadAt(Instant.now());
            notifications.save(row);
        }
        return view(row);
    }

    @Transactional
    public ReadAllView markAllRead(DistributorPrincipal principal) {
        int updated = notifications.markAllRead(principal.memberId(), Instant.now());
        return new ReadAllView(0, updated);
    }

    // ── email preferences ───────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public PrefsView prefs(DistributorPrincipal principal) {
        DistributorMember member = members.findByIdAndCompanyId(principal.memberId(), principal.companyId())
                .orElseThrow(DistributorException::forbidden);
        Map<String, Boolean> saved = prefs.findByMemberId(member.getId()).stream()
                .collect(Collectors.toMap(DistributorNotificationPref::getEvent, DistributorNotificationPref::isEmail, (a, b) -> b));
        Map<String, Channels> events = new LinkedHashMap<>();
        for (String event : EVENTS) events.put(event, new Channels(saved.getOrDefault(event, true), false));
        return new PrefsView(new EmailAddress(member.getEmail()), new Whatsapp("", false), events);
    }

    @Transactional
    public PrefsView savePrefs(DistributorPrincipal principal, PrefsInput input) {
        if (input == null || input.events() == null) throw DistributorException.invalid("events", "Send the events to change");
        for (String event : input.events().keySet()) {
            if (!EVENTS.contains(event)) throw DistributorException.invalid("events", "Unknown event " + cut(event, 40));
        }
        Map<String, DistributorNotificationPref> existing = prefs.findByMemberId(principal.memberId()).stream()
                .collect(Collectors.toMap(DistributorNotificationPref::getEvent, p -> p, (a, b) -> b));
        List<DistributorNotificationPref> changed = new ArrayList<>();
        input.events().forEach((event, channels) -> {
            if (channels == null || channels.email() == null) return;   // whatsapp is not offered: ignored
            DistributorNotificationPref pref = existing.get(event);
            if (pref == null) {
                changed.add(new DistributorNotificationPref(principal.memberId(), event, channels.email()));
            } else if (pref.isEmail() != channels.email()) {
                pref.setEmail(channels.email());
                changed.add(pref);
            }
        });
        prefs.saveAll(changed);
        if (!changed.isEmpty() && audit != null) {
            audit.success("DISTRIBUTOR_NOTIFICATION_PREFS", "DistributorMember", principal.memberId(), "count", changed.size());
        }
        return prefs(principal);
    }

    // ── housekeeping ────────────────────────────────────────────────────────────

    /** Feeds keep 180 days. Idempotent, so running on both servers is harmless. */
    @Scheduled(cron = "${distributor.notifications.cleanup-cron:0 40 3 * * *}", zone = "Asia/Dubai")
    @Transactional
    public void deleteOld() {
        int removed = notifications.deleteOlderThan(Instant.now().minus(KEEP));
        if (removed > 0) log.info("[DISTRIBUTOR] removed {} notification(s) older than 180 days", removed);
    }

    private NotificationView view(DistributorNotification row) {
        Map<String, Object> params;
        try {
            params = objectMapper.readValue(row.getParamsJson(), new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception e) {
            params = Map.of();
        }
        return new NotificationView(row.getId(), row.getEvent(), params, row.getHref(), row.getCreatedAt(), row.getReadAt());
    }

    private static String cut(String value, int max) {
        if (value == null) return null;
        return value.length() <= max ? value : value.substring(0, max);
    }
}
