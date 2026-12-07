package com.buyology.ecommerce.activity.service;

import com.buyology.ecommerce.activity.domain.ActivityEvent;
import com.buyology.ecommerce.common.audit.AuditActions;
import com.buyology.ecommerce.common.audit.AuditDetails;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Copies a staff account or role change from audit_events into the activity history, so the Activity
 * page has one source. Called by {@code AuditEventWriter} right after it saves the audit row (already
 * off the request thread), and by {@link AuditActivityBackfill} for the rows written before this
 * existed. The audit row's id is kept, and is unique, so a row is never copied twice.
 */
@Component
public class AuditActivityCopy {

    private static final Logger log = LoggerFactory.getLogger(AuditActivityCopy.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final ActivityEventWriter writer;
    private final JdbcTemplate jdbc;

    public AuditActivityCopy(ActivityEventWriter writer, JdbcTemplate jdbc) {
        this.writer = writer;
        this.jdbc = jdbc;
    }

    /** Whether an audit row belongs in the activity history: a successful account or role change. */
    public static boolean wanted(String action, String outcome) {
        return action != null && ActivityActions.FROM_AUDIT.contains(action) && "SUCCESS".equals(outcome);
    }

    /** Copies one audit row. Never throws. */
    public void copy(UUID auditId, Instant at, UUID actorId, String action, String entityType, String entityId,
                     String metadata) {
        try {
            if (auditId == null) return;
            ActivityEvent e = new ActivityEvent();
            e.setId(UUID.randomUUID());
            e.setSourceAuditId(auditId);
            e.setCreatedAt(at == null ? Instant.now() : at);
            e.setActorId(actorId);
            e.setAction(action);
            e.setEntityType(entityType == null ? AuditActions.USERS : entityType);
            e.setEntityId(entityId);
            e.setEntityLabel(ActivityService.cut(label(e.getEntityType(), entityId), ActivityService.MAX_LABEL));
            e.setChanges(changes(action, metadata).toJson());
            e.setOutcome("SUCCESS");
            writer.save(e);
        } catch (Exception ex) {
            log.warn("Audit row {} not copied to the activity history: {}", auditId, ex.getClass().getSimpleName());
        }
    }

    /**
     * The audit details in the activity history's terms. Roles and permission codes only, the same
     * values the audit row holds:
     * <ul>
     *   <li>a role given or a new account's roles: one {@code role → NAME} each;</li>
     *   <li>a role taken away: {@code role NAME →};</li>
     *   <li>a per-account permission: {@code permission → code ALLOW}, or {@code permission code DENY →} when removed;</li>
     *   <li>a role's permissions: one {@code permission → code} per {@code +code}, {@code permission code →} per {@code -code}.</li>
     * </ul>
     */
    static ActivityChanges changes(String action, String metadata) {
        ActivityChanges c = ActivityChanges.of();
        JsonNode d = parse(metadata);
        if (d == null) return c;
        String role = text(d, AuditDetails.ROLE);
        String permission = text(d, AuditDetails.PERMISSION);
        String from = text(d, AuditDetails.FROM);
        String to = text(d, AuditDetails.TO);
        switch (action) {
            case AuditActions.ADMIN_CREATE, AuditActions.ADMIN_ROLE_ASSIGN -> split(role).forEach(r -> c.set("role", r));
            case AuditActions.ADMIN_ROLE_REMOVE -> split(role).forEach(r -> c.change("role", r, null));
            case AuditActions.ADMIN_PERMISSION_CHANGE -> {
                if (permission == null) break;
                if (to != null) c.change("permission", from == null ? null : permission + " " + from, permission + " " + to);
                else if (from != null) c.change("permission", permission + " " + from, null);
                else c.set("permission", permission);
            }
            case AuditActions.ROLE_PERMISSION_CHANGE -> {
                for (String code : split(permission)) {
                    if (code.startsWith("+")) c.set("permission", code.substring(1));
                    else if (code.startsWith("-")) c.change("permission", code.substring(1), null);
                    else c.set("permission", code);
                }
            }
            default -> {
                if (role != null) split(role).forEach(r -> c.set("role", r));
            }
        }
        return c;
    }

    /** How people know the item: a staff member by name (else email), a role by its name. */
    private String label(String entityType, String entityId) {
        UUID id = uuid(entityId);
        if (id == null) return null;
        try {
            if (AuditActions.ROLES.equals(entityType)) {
                return first(jdbc.queryForList("SELECT name FROM roles WHERE id = ?", String.class, id));
            }
            String name = first(jdbc.queryForList(
                    "SELECT trim(concat_ws(' ', first_name, last_name)) FROM users WHERE id = ?", String.class, id));
            if (name != null) return name;
            return first(jdbc.queryForList(
                    "SELECT email FROM auth_credentials WHERE user_id = ? AND email IS NOT NULL ORDER BY email LIMIT 1",
                    String.class, id));
        } catch (Exception ex) {
            return null;
        }
    }

    private static String first(List<String> values) {
        return values.stream().filter(v -> v != null && !v.isBlank()).findFirst().orElse(null);
    }

    private static List<String> split(String names) {
        if (names == null) return List.of();
        return java.util.Arrays.stream(names.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    private static JsonNode parse(String metadata) {
        if (metadata == null || metadata.isBlank()) return null;
        try {
            JsonNode n = JSON.readTree(metadata);
            return n != null && n.isObject() ? n : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String text(JsonNode d, String key) {
        JsonNode v = d.get(key);
        if (v == null || v.isNull()) return null;
        String s = v.asText().strip();
        return s.isEmpty() ? null : s;
    }

    private static UUID uuid(String s) {
        try {
            return s == null ? null : UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
