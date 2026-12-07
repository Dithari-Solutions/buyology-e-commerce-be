package com.buyology.ecommerce.activity.service;

import com.buyology.ecommerce.activity.domain.ActivityEvent;
import com.buyology.ecommerce.activity.dto.ActivityEntryResponse;
import com.buyology.ecommerce.activity.repository.ActivityEventRepository;
import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.common.response.PageResponse;
import com.buyology.ecommerce.store.domain.Store;
import com.buyology.ecommerce.user.domain.Users;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Reads the activity history for {@code GET /api/admin/activity}: filtered, newest first, paged. */
@Service
public class ActivityQueryService {

    public static final int MAX_SIZE = 100;
    private static final ObjectMapper JSON = new ObjectMapper();

    /** The query's filters; every one is optional. {@code to} is exclusive. */
    public record Filters(String q, String entityType, String entityId, String action, UUID actorId, Instant from,
                          Instant to) {
    }

    private final ActivityEventRepository repo;
    private final NamedParameterJdbcTemplate jdbc;

    public ActivityQueryService(ActivityEventRepository repo, NamedParameterJdbcTemplate jdbc) {
        this.repo = repo;
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public PageResponse<ActivityEntryResponse> list(Filters f, int page, int size) {
        int p = Math.max(0, page);
        int s = Math.min(MAX_SIZE, Math.max(1, size));
        Page<ActivityEvent> rows = repo.findAll(spec(f),
                PageRequest.of(p, s, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"))));
        return PageResponse.of(rows, entries(rows.getContent()));
    }

    // ── Filters ──────────────────────────────────────────────────────────────

    static Specification<ActivityEvent> spec(Filters f) {
        return (root, query, cb) -> {
            List<Predicate> where = new ArrayList<>();
            if (present(f.entityType())) where.add(cb.equal(root.get("entityType"), f.entityType().strip()));
            if (present(f.entityId())) where.add(cb.equal(root.get("entityId"), f.entityId().strip()));
            if (present(f.action())) where.add(cb.equal(root.get("action"), f.action().strip()));
            if (f.actorId() != null) where.add(cb.equal(root.get("actorId"), f.actorId()));
            if (f.from() != null) where.add(cb.greaterThanOrEqualTo(root.<Instant>get("createdAt"), f.from()));
            if (f.to() != null) where.add(cb.lessThan(root.<Instant>get("createdAt"), f.to()));
            if (present(f.q())) where.add(matches(root, query, cb, likePattern(f.q())));
            return cb.and(where.toArray(Predicate[]::new));
        };
    }

    /** The person's name or email, the item's label, or the store's name contains the words. */
    private static Predicate matches(Root<ActivityEvent> root, jakarta.persistence.criteria.CriteriaQuery<?> query,
                                     CriteriaBuilder cb, String pattern) {
        Subquery<UUID> byName = query.subquery(UUID.class);
        Root<Users> u = byName.from(Users.class);
        Expression<String> fullName = cb.concat(cb.concat(cb.coalesce(u.<String>get("firstName"), ""), " "),
                cb.coalesce(u.<String>get("lastName"), ""));
        byName.select(u.<UUID>get("id")).where(cb.like(cb.lower(fullName), pattern, '\\'));

        Subquery<UUID> byEmail = query.subquery(UUID.class);
        Root<AuthCredentials> c = byEmail.from(AuthCredentials.class);
        byEmail.select(c.<UUID>get("userId")).where(cb.like(cb.lower(c.<String>get("email")), pattern, '\\'));

        Subquery<UUID> byStore = query.subquery(UUID.class);
        Root<Store> st = byStore.from(Store.class);
        byStore.select(st.<UUID>get("id")).where(cb.like(cb.lower(st.<String>get("name")), pattern, '\\'));

        return cb.or(
                cb.like(cb.lower(root.<String>get("entityLabel")), pattern, '\\'),
                root.get("actorId").in(byName),
                root.get("actorId").in(byEmail),
                root.get("storeId").in(byStore));
    }

    /** "%text%", lower case, with LIKE's own wildcards taken literally. */
    static String likePattern(String q) {
        String t = q.strip().toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + t + "%";
    }

    private static boolean present(String s) {
        return s != null && !s.isBlank();
    }

    // ── Names, looked up when read ───────────────────────────────────────────

    private List<ActivityEntryResponse> entries(List<ActivityEvent> rows) {
        Set<UUID> actorIds = rows.stream().map(ActivityEvent::getActorId).filter(Objects::nonNull).collect(Collectors.toSet());
        Set<UUID> storeIds = rows.stream().map(ActivityEvent::getStoreId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<UUID, String[]> people = people(actorIds);
        Map<UUID, String> stores = stores(storeIds);
        List<ActivityEntryResponse> out = new ArrayList<>(rows.size());
        for (ActivityEvent e : rows) {
            String[] who = e.getActorId() == null ? null : people.get(e.getActorId());
            out.add(new ActivityEntryResponse(
                    e.getId(), e.getCreatedAt(), e.getActorId(),
                    who == null ? null : who[0], who == null ? null : who[1],
                    e.getAction(), e.getEntityType(), e.getEntityId(), e.getEntityLabel(),
                    e.getStoreId(), e.getStoreId() == null ? null : stores.get(e.getStoreId()),
                    changes(e.getChanges()), e.getNote(), e.getOutcome()));
        }
        return out;
    }

    /** id → {name, email}. A deleted (anonymised) account is left out, so it reads "A staff member". */
    private Map<UUID, String[]> people(Set<UUID> ids) {
        Map<UUID, String[]> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        MapSqlParameterSource p = new MapSqlParameterSource("ids", ids);
        jdbc.query("SELECT id, first_name, last_name FROM users WHERE id IN (:ids) AND deleted_at IS NULL", p, rs -> {
            String name = (nz(rs.getString("first_name")) + " " + nz(rs.getString("last_name"))).strip();
            out.put(rs.getObject("id", UUID.class), new String[]{name.isEmpty() ? null : name, null});
        });
        jdbc.query("SELECT user_id, email FROM auth_credentials WHERE user_id IN (:ids) AND email IS NOT NULL ORDER BY email",
                p, rs -> {
                    String[] who = out.get(rs.getObject("user_id", UUID.class));
                    if (who != null && who[1] == null) who[1] = rs.getString("email");
                });
        return out;
    }

    private Map<UUID, String> stores(Set<UUID> ids) {
        Map<UUID, String> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        jdbc.query("SELECT id, name FROM stores WHERE id IN (:ids)", new MapSqlParameterSource("ids", ids),
                rs -> {
                    out.put(rs.getObject("id", UUID.class), rs.getString("name"));
                });
        return out;
    }

    static List<ActivityEntryResponse.Change> changes(String json) {
        if (json == null || json.isBlank()) return List.of();
        try {
            JsonNode list = JSON.readTree(json);
            if (list == null || !list.isArray()) return List.of();
            List<ActivityEntryResponse.Change> out = new ArrayList<>();
            for (JsonNode c : list) {
                String field = text(c, "field");
                if (field != null) out.add(new ActivityEntryResponse.Change(field, text(c, "from"), text(c, "to")));
            }
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String text(JsonNode n, String key) {
        JsonNode v = n.get(key);
        return v == null || v.isNull() ? null : v.asText();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
