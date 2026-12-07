package com.buyology.ecommerce.activity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Copies the staff account and role changes recorded before the activity history existed, so the
 * Activity page starts with them instead of empty. Order, product and store changes were never
 * recorded before, so their history starts on the day this is deployed.
 *
 * <p>Runs once per start on its own thread, in batches, and only picks audit rows not yet copied (the
 * copy keeps the audit row's id, which is unique), so it is safe on every start and on two servers at
 * once. It never stops or slows the start-up: any failure is logged and left for the next start.
 */
@Component
public class AuditActivityBackfill implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AuditActivityBackfill.class);
    private static final int BATCH = 500;
    private static final int MAX_BATCHES = 200;

    private final JdbcTemplate jdbc;
    private final AuditActivityCopy copy;

    public AuditActivityBackfill(JdbcTemplate jdbc, AuditActivityCopy copy) {
        this.jdbc = jdbc;
        this.copy = copy;
    }

    @Override
    public void run(ApplicationArguments args) {
        Thread t = new Thread(this::backfill, "activity-backfill");
        t.setDaemon(true);
        t.start();
    }

    void backfill() {
        try {
            String actions = String.join(",", ActivityActions.FROM_AUDIT.stream().map(a -> "'" + a + "'").sorted().toList());
            String sql = "SELECT ae.id, ae.created_at, ae.actor_id, ae.action, ae.entity_type, ae.entity_id, ae.metadata"
                    + " FROM audit_events ae"
                    + " WHERE ae.action IN (" + actions + ") AND ae.outcome = 'SUCCESS'"
                    + " AND NOT EXISTS (SELECT 1 FROM activity_events x WHERE x.source_audit_id = ae.id)"
                    + " ORDER BY ae.created_at LIMIT " + BATCH;
            Set<UUID> tried = new HashSet<>();
            int copied = 0;
            for (int batch = 0; batch < MAX_BATCHES; batch++) {
                List<Row> rows = jdbc.query(sql, (rs, i) -> new Row(
                        rs.getObject("id", UUID.class),
                        rs.getTimestamp("created_at"),
                        rs.getObject("actor_id", UUID.class),
                        rs.getString("action"),
                        rs.getString("entity_type"),
                        rs.getString("entity_id"),
                        rs.getString("metadata")));
                // A row that failed to copy comes back in the next batch; stop rather than loop on it.
                List<Row> fresh = rows.stream().filter(r -> tried.add(r.id())).toList();
                if (fresh.isEmpty()) break;
                for (Row r : fresh) {
                    copy.copy(r.id(), r.at() == null ? null : r.at().toInstant(), r.actorId(), r.action(),
                            r.entityType(), r.entityId(), r.metadata());
                    copied++;
                }
            }
            if (copied > 0) log.info("Activity history: copied {} earlier staff account and role changes", copied);
        } catch (Exception e) {
            log.warn("Activity history backfill skipped this start: {}", e.getClass().getSimpleName());
        }
    }

    private record Row(UUID id, Timestamp at, UUID actorId, String action, String entityType, String entityId,
                       String metadata) {
    }
}
