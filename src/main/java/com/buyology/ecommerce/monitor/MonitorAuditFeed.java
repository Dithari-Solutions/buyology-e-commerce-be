package com.buyology.ecommerce.monitor;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.common.audit.AuditActions;
import com.buyology.ecommerce.common.audit.AuditDetails;
import com.buyology.ecommerce.common.audit.AuditEvent;
import com.buyology.ecommerce.common.audit.AuditEventRepository;
import com.buyology.ecommerce.role.PrivilegedAccounts;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The audit events Sentinel pulls from {@code /internal/monitor/audit-events}, oldest first, a page at a
 * time after a {@code (created_at, id)} cursor.
 *
 * <p>What leaves is decided here, field by field. A customer's email or phone never does:
 * <ul>
 *   <li>{@code actorEmail} only for staff, found with one lookup for the whole page;</li>
 *   <li>{@code entityRef} is a keyed hash wherever the stored entity id is something a person typed (the
 *       email tried at a failed sign-in), and for anything that is not an id at all;</li>
 *   <li>{@code reason} only when the stored metadata is a short code such as {@code invalid_credentials};</li>
 *   <li>{@code details} only the keys in {@link AuditDetails#KEYS}, and only plain names and counts;</li>
 *   <li>an address in the user agent, which the caller wrote and could fill with anything, is masked.</li>
 * </ul>
 */
@Service
public class MonitorAuditFeed {

    public static final int DEFAULT_LIMIT = 500;
    public static final int MAX_LIMIT = 1000;

    // Postgres orders uuid values byte by byte, so this is above every id: "after this instant" alone.
    static final UUID AFTER_EVERY_ID = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");

    private static final Pattern ID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    private static final Pattern SHORT_CODE = Pattern.compile("^[a-z0-9_]{1,40}$");
    // Role names, permission codes, account types and +code/-code lists: nothing else is a detail.
    private static final Pattern DETAIL_TEXT = Pattern.compile("^[A-Za-z0-9_:.,+\\- ]{0,500}$");
    private static final Pattern PHONE_LIKE = Pattern.compile("\\d{7,}");
    private static final Pattern EMAIL_LIKE = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+");
    private static final String SUPPLIER = "SUPPLIER";

    private final AuditEventRepository events;
    private final UserRoleRepository userRoles;
    private final UserRepository users;
    private final AuthCredentialRepository credentials;
    private final MonitorToken token;
    private final ObjectMapper json;

    public MonitorAuditFeed(AuditEventRepository events,
                            UserRoleRepository userRoles,
                            UserRepository users,
                            AuthCredentialRepository credentials,
                            MonitorToken token,
                            ObjectMapper json) {
        this.events = events;
        this.userRoles = userRoles;
        this.users = users;
        this.credentials = credentials;
        this.token = token;
        this.json = json;
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Event(String id, String at, String action, String outcome,
                        String actorId, String actorEmail, boolean actorStaff,
                        String entityType, String entityRef, String ip, String userAgent,
                        String reason, Map<String, Object> details) {
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Next(String after, String afterId) {
    }

    /** {@code next} is null when the page was not full: the caller has everything up to now. */
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Page(List<Event> events, Next next) {
    }

    /**
     * One page. {@code after} null starts from the oldest event; {@code afterId} null with an
     * {@code after} means strictly after that instant.
     */
    @Transactional(readOnly = true)
    public Page page(Instant after, UUID afterId, int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT);
        }
        List<AuditEvent> rows = after == null
                ? events.findMonitorPageFromStart(limit)
                : events.findMonitorPageAfter(after, afterId == null ? AFTER_EVERY_ID : afterId, limit);

        Map<UUID, String> staff = staffEmails(rows.stream()
                .map(AuditEvent::getActorId).filter(Objects::nonNull).collect(Collectors.toSet()));

        List<Event> page = new ArrayList<>(rows.size());
        for (AuditEvent row : rows) {
            UUID actor = row.getActorId();
            boolean actorStaff = actor != null && staff.containsKey(actor);
            page.add(new Event(
                    String.valueOf(row.getId()),
                    instant(row.getCreatedAt()),
                    row.getAction(),
                    row.getOutcome(),
                    actor == null ? null : actor.toString(),
                    actorStaff ? staff.get(actor) : null,
                    actorStaff,
                    row.getEntityType(),
                    entityRef(row),
                    row.getIpAddress(),
                    userAgent(row.getUserAgent()),
                    reason(row.getMetadata()),
                    details(row.getMetadata())));
        }

        Next next = null;
        if (rows.size() == limit) {
            AuditEvent last = rows.get(rows.size() - 1);
            next = new Next(instant(last.getCreatedAt()), String.valueOf(last.getId()));
        }
        return new Page(page, next);
    }

    /**
     * Staff among these actors, with the address they sign in with (null when none is on file).
     *
     * <p>Staff means one of our own people: holding any role but SUPPLIER (a supplier is an outside
     * company), or an ADMIN account with no role at all, which is the legacy full-dashboard kind. A
     * customer holds no role. Three queries for the page, whatever its size.
     */
    Map<UUID, String> staffEmails(Set<UUID> actorIds) {
        if (actorIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<String>> rolesByUser = new HashMap<>();
        for (Object[] row : userRoles.findUserIdAndRoleNameByUserIdIn(actorIds)) {
            rolesByUser.computeIfAbsent((UUID) row[0], id -> new ArrayList<>()).add((String) row[1]);
        }
        Map<UUID, Users.UserType> typeByUser = new HashMap<>();
        for (Users user : users.findAllById(actorIds)) {
            typeByUser.put(user.getId(), user.getUserType());
        }

        Set<UUID> staffIds = new LinkedHashSet<>();
        for (UUID id : actorIds) {
            if (isStaff(typeByUser.get(id), rolesByUser.getOrDefault(id, List.of()))) {
                staffIds.add(id);
            }
        }
        if (staffIds.isEmpty()) {
            return Map.of();
        }

        Map<UUID, String> emails = new HashMap<>();
        for (AuthCredentials login : credentials.findByUserIdIn(staffIds)) {
            String email = login.getEmail();
            if (email == null || email.isBlank()) continue;
            // The password login is the address they are known by; a social one only if it is all there is.
            if ("LOCAL".equalsIgnoreCase(login.getProvider()) || !emails.containsKey(login.getUserId())) {
                emails.put(login.getUserId(), email);
            }
        }
        Map<UUID, String> result = new HashMap<>();
        for (UUID id : staffIds) {
            result.put(id, emails.get(id));
        }
        return result;
    }

    static boolean isStaff(Users.UserType type, Collection<String> roleNames) {
        if (PrivilegedAccounts.isSupplierOnly(roleNames)) {
            return false;
        }
        return roleNames.stream().anyMatch(name -> !SUPPLIER.equalsIgnoreCase(name))
                || type == Users.UserType.ADMIN;
    }

    private String entityRef(AuditEvent row) {
        String id = row.getEntityId();
        if (id == null) {
            return null;
        }
        // A failed sign-in stores the email exactly as it was typed. Anything else that is not an id is
        // hashed too, so a future call site that stores a typed value cannot leak it through here.
        boolean typed = AuditActions.AUTH_LOGIN.equals(row.getAction()) && !"SUCCESS".equals(row.getOutcome());
        return typed || !ID.matcher(id).matches() ? token.ref(id) : id;
    }

    private static String reason(String metadata) {
        return metadata != null && SHORT_CODE.matcher(metadata).matches() ? metadata : null;
    }

    private Map<String, Object> details(String metadata) {
        Map<String, Object> details = new LinkedHashMap<>();
        if (metadata == null || !metadata.startsWith("{")) {
            return details;
        }
        JsonNode node;
        try {
            node = json.readTree(metadata);
        } catch (Exception e) {
            return details;
        }
        if (node == null || !node.isObject()) {
            return details;
        }
        for (String key : AuditDetails.KEYS) {
            JsonNode value = node.get(key);
            if (value == null) continue;
            if (value.isIntegralNumber()) {
                details.put(key, value.asLong());
            } else if (value.isTextual() && safeText(value.asText())) {
                details.put(key, value.asText());
            }
        }
        return details;
    }

    private static boolean safeText(String value) {
        return DETAIL_TEXT.matcher(value).matches() && !PHONE_LIKE.matcher(value).find();
    }

    private static String userAgent(String ua) {
        return ua == null ? null : EMAIL_LIKE.matcher(ua).replaceAll("[email]");
    }

    /** Full precision: the cursor must name the stored instant exactly, or a page could repeat forever. */
    private static String instant(Instant at) {
        return at == null ? null : DateTimeFormatter.ISO_INSTANT.format(at);
    }
}
