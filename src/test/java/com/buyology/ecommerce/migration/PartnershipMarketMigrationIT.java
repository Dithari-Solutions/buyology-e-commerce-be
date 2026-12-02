package com.buyology.ecommerce.migration;

import com.buyology.ecommerce.partnership.PartnershipRequest;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V70 against a partnership_requests table as V63 created it, holding a request from before the
 * market column: the migration applies once, leaves that request on the main site (NULL market),
 * and Hibernate's {@code validate} — production's ddl-auto — accepts the entity.
 */
@Testcontainers
class PartnershipMarketMigrationIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    private static Connection connect() throws Exception {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static Flyway flyway() {
        return Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .baselineOnMigrate(true)
                .baselineVersion("69")
                .target("70")
                .locations("classpath:db/migration")
                .load();
    }

    @Test
    void v70AddsTheMarketColumnAndHibernateValidatesTheEntity() throws Exception {
        UUID existing = UUID.randomUUID();
        try (Connection c = connect(); Statement s = c.createStatement();
             InputStream v63 = getClass().getResourceAsStream("/db/migration/V63__partnership_requests.sql")) {
            assertNotNull(v63);
            s.execute(new String(v63.readAllBytes(), StandardCharsets.UTF_8));
            s.execute("INSERT INTO partnership_requests (id, payload) VALUES ('" + existing + "', '{\"name\":\"Before V70\"}')");
        }

        MigrateResult first = flyway().migrate();
        assertTrue(first.success);
        assertEquals(1, first.migrationsExecuted, "only V70 is pending after a V69 baseline");
        assertEquals(0, flyway().migrate().migrationsExecuted, "re-running must not re-apply V70");

        try (Connection c = connect(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT market FROM partnership_requests WHERE id = '" + existing + "'")) {
            assertTrue(rs.next());
            assertNull(rs.getString(1), "requests from before V70 came from business.buyology.online");
        }

        // The entity is validated as it is today, so bring the table up to date first. V79 is the only
        // later migration that touches partnership_requests; the others need tables this test never creates.
        try (Connection c = connect(); Statement s = c.createStatement();
             InputStream v79 = getClass().getResourceAsStream("/db/migration/V79__partnership_confirmation_limit.sql")) {
            assertNotNull(v79);
            s.execute(new String(v79.readAllBytes(), StandardCharsets.UTF_8));
        }

        StandardServiceRegistry registry = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.JAKARTA_JDBC_URL, postgres.getJdbcUrl())
                .applySetting(AvailableSettings.JAKARTA_JDBC_USER, postgres.getUsername())
                .applySetting(AvailableSettings.JAKARTA_JDBC_PASSWORD, postgres.getPassword())
                .applySetting(AvailableSettings.HBM2DDL_AUTO, "validate")
                .build();
        try {
            assertDoesNotThrow(() -> new MetadataSources(registry)
                    .addAnnotatedClass(PartnershipRequest.class)
                    .buildMetadata()
                    .buildSessionFactory()
                    .close());
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }
}
