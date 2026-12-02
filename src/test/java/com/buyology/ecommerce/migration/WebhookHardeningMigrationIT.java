package com.buyology.ecommerce.migration;

import com.buyology.ecommerce.membership.domain.CreditPaybackAttempt;
import com.buyology.ecommerce.payment.domain.ProcessedWebhookEvent;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.output.MigrateResult;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V71 and V72 against tables shaped like production's.
 *
 * <p>Both are guarded for a fresh database, so FlywayBaselineMigrationIT walks past their real work.
 * This starts from a schema that already has the tables, which is the only case that matters: a
 * failure here is a failed deploy.
 */
@Testcontainers
class WebhookHardeningMigrationIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    private static final String LEDGER = "CREATE TABLE processed_webhook_events (id UUID PRIMARY KEY, "
            + "event_key VARCHAR(150) NOT NULL, created_at TIMESTAMPTZ NOT NULL";

    private static Connection connect() throws Exception {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static Flyway flyway() {
        return Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .baselineOnMigrate(true)
                .baselineVersion("70")
                .target("72")
                .locations("classpath:db/migration")
                .load();
    }

    private static void run(String... statements) throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            for (String statement : statements) s.execute(statement);
        }
    }

    private static long count(String query) throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(query)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static long uniqueKeysOnEventKey() throws Exception {
        return count("SELECT count(*) FROM pg_indexes WHERE tablename = 'processed_webhook_events' "
                + "AND indexdef LIKE 'CREATE UNIQUE%' AND indexdef LIKE '%(event_key)%'");
    }

    private static String insertEvent(String key) {
        return "INSERT INTO processed_webhook_events (id, event_key, created_at) VALUES ('"
                + UUID.randomUUID() + "', '" + key + "', now())";
    }

    @BeforeEach
    void productionShapedSchema() throws Exception {
        run("DROP SCHEMA public CASCADE", "CREATE SCHEMA public", "CREATE TABLE credit_usages (id UUID PRIMARY KEY)");
    }

    @Test
    void bothApplyOnceAndHibernateValidatesTheEntities() throws Exception {
        run(LEDGER + ", CONSTRAINT uq_processed_webhook_event_key UNIQUE (event_key))");

        MigrateResult first = flyway().migrate();
        assertTrue(first.success);
        assertEquals(2, first.migrationsExecuted, "only V71 and V72 are pending after a V70 baseline");
        assertEquals(0, flyway().migrate().migrationsExecuted, "re-running must not re-apply them");

        StandardServiceRegistry registry = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.JAKARTA_JDBC_URL, postgres.getJdbcUrl())
                .applySetting(AvailableSettings.JAKARTA_JDBC_USER, postgres.getUsername())
                .applySetting(AvailableSettings.JAKARTA_JDBC_PASSWORD, postgres.getPassword())
                .applySetting(AvailableSettings.HBM2DDL_AUTO, "validate")
                .build();
        try {
            assertDoesNotThrow(() -> new MetadataSources(registry)
                    .addAnnotatedClass(CreditPaybackAttempt.class)
                    .addAnnotatedClass(ProcessedWebhookEvent.class)
                    .buildMetadata()
                    .buildSessionFactory()
                    .close());
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }

    @Test
    void oneCheckoutCannotBeStoredTwice() throws Exception {
        run(LEDGER + ", CONSTRAINT uq_processed_webhook_event_key UNIQUE (event_key))");
        flyway().migrate();

        String insert = "INSERT INTO credit_payback_attempts (id, usage_id, paymob_order_id, merchant_order_id, "
                + "amount_cents, currency) VALUES ('%s', '%s', 555, 'CRED-x', 5000, 'AED')";
        run(insert.formatted(UUID.randomUUID(), UUID.randomUUID()));
        assertThrows(SQLException.class, () -> run(insert.formatted(UUID.randomUUID(), UUID.randomUUID())));
    }

    @Test
    void anExistingLedgerKeyIsLeftAlone() throws Exception {
        run(LEDGER + ", CONSTRAINT uq_processed_webhook_event_key UNIQUE (event_key))");

        flyway().migrate();

        assertEquals(1, uniqueKeysOnEventKey(), "no second index on a table that already has its key");
    }

    @Test
    void aMissingLedgerKeyIsAddedAndTheClaimThenSkipsARepeat() throws Exception {
        run(LEDGER + ")");
        assertEquals(0, uniqueKeysOnEventKey());

        flyway().migrate();

        assertEquals(1, uniqueKeysOnEventKey());
        String claim = insertEvent("36914143:success") + " ON CONFLICT DO NOTHING";
        run(claim, claim.replaceFirst("'[0-9a-f-]{36}'", "'" + UUID.randomUUID() + "'"));
        assertEquals(1, count("SELECT count(*) FROM processed_webhook_events"));
    }

    /**
     * Building the key takes a lock that waits for any open writer, and every later webhook insert then
     * queues behind that wait. So it gives up instead, which rolls the deploy back and can be retried.
     */
    @Test
    void anOpenWriterMakesItGiveUpRatherThanQueueEveryWebhookBehindIt() throws Exception {
        run(LEDGER + ")");
        ExecutorService deploy = Executors.newSingleThreadExecutor();
        try (Connection writer = connect()) {
            writer.setAutoCommit(false);
            try (Statement s = writer.createStatement()) {
                s.execute(insertEvent("36914143:pending"));
            }

            Future<?> migrating = deploy.submit(() -> flyway().migrate());
            ExecutionException gaveUp = assertThrows(ExecutionException.class, () -> migrating.get(30, TimeUnit.SECONDS),
                    "Flyway must fail on its own while the writer is still open");
            assertInstanceOf(FlywayException.class, gaveUp.getCause());
            writer.rollback();
        } finally {
            deploy.shutdownNow();
        }

        assertTrue(flyway().migrate().success, "a retry after the writer finishes goes through");
        assertEquals(1, uniqueKeysOnEventKey());
    }

    @Test
    void duplicatesInTheLedgerDoNotStopTheDeploy() throws Exception {
        run(LEDGER + ")", insertEvent("36914143:success"), insertEvent("36914143:success"));

        assertTrue(flyway().migrate().success, "a failed migration here would roll the whole deploy back");

        assertEquals(0, uniqueKeysOnEventKey());
        assertEquals(2, count("SELECT count(*) FROM processed_webhook_events"), "nothing is deleted");
    }
}
