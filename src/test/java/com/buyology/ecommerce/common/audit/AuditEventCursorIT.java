package com.buyology.ecommerce.common.audit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The monitor feed's cursor against a real Postgres: every event exactly once, oldest first, when
 * several share one instant down to the microsecond, and with ids compared the way Postgres orders them.
 *
 * <p>Same Postgres-backed slice as {@code SiteVisitMetricsIT} (Flyway off, Hibernate owns the schema).
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Testcontainers
class AuditEventCursorIT {

    // Postgres orders uuid values byte by byte, so this is above every id.
    private static final UUID AFTER_EVERY_ID = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired
    AuditEventRepository repository;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TestEntityManager entities;

    private void save(int count, Instant at) {
        for (int i = 0; i < count; i++) {
            AuditEvent event = new AuditEvent();
            event.setAction("AUTH_LOGIN");
            event.setOutcome("SUCCESS");
            repository.saveAndFlush(event);
            // created_at is set on insert and not updatable through the entity, so pin it here.
            jdbc.update("UPDATE audit_events SET created_at = ? WHERE id = ?", OffsetDateTime.ofInstant(at, ZoneOffset.UTC), event.getId());
        }
        // Otherwise the queries hand back the cached entities, still holding the insert time.
        entities.clear();
    }

    @Test
    void pagingVisitsEveryEventOnceEvenWhenManyShareAnInstant() {
        Instant tie = Instant.parse("2026-11-22T10:00:00.123456Z");
        save(2, tie.minusSeconds(60));
        save(7, tie);
        save(3, tie.plusNanos(1_000));

        List<UUID> seen = new ArrayList<>();
        List<AuditEvent> page = repository.findMonitorPageFromStart(3);
        while (true) {
            page.forEach(e -> seen.add(e.getId()));
            if (page.size() < 3) break;
            AuditEvent last = page.get(page.size() - 1);
            page = repository.findMonitorPageAfter(last.getCreatedAt(), last.getId(), 3);
        }

        assertEquals(12, seen.size());
        Set<UUID> distinct = new HashSet<>(seen);
        assertEquals(12, distinct.size(), "an event was sent twice");
        List<Instant> times = seen.stream().map(id -> repository.findById(id).orElseThrow().getCreatedAt()).toList();
        for (int i = 1; i < times.size(); i++) {
            assertFalse(times.get(i).isBefore(times.get(i - 1)), "not oldest first at " + i);
        }
    }

    @Test
    void anInstantAloneMeansStrictlyAfterIt() {
        Instant at = Instant.parse("2026-11-22T10:00:00Z");
        save(2, at);
        save(1, at.plusSeconds(1));
        List<AuditEvent> after = repository.findMonitorPageAfter(at, AFTER_EVERY_ID, 10);
        assertEquals(1, after.size());
        assertEquals(at.plusSeconds(1), after.get(0).getCreatedAt());
    }
}
