package com.buyology.ecommerce.migration;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V73 against a real Postgres, on a table holding rows, the way production will meet it.
 *
 * <p>The claim being tested is that a replica still on the previous image keeps working: it inserts
 * and updates carts without knowing the column exists.
 */
@Testcontainers
class CartVersionMigrationIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    private static String migration() throws Exception {
        try (var in = CartVersionMigrationIT.class
                .getResourceAsStream("/db/migration/V73__cart_optimistic_version.sql")) {
            assertNotNull(in);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Connection connect() throws Exception {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    @Test
    void existingRowsGetZeroAndThePreviousImageKeepsInsertingAndUpdating() throws Exception {
        UUID existing = UUID.randomUUID();
        UUID inserted = UUID.randomUUID();
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE carts(id UUID PRIMARY KEY, status VARCHAR(20) NOT NULL)");
            s.execute("INSERT INTO carts(id, status) VALUES ('" + existing + "', 'ACTIVE')");

            // Inside a transaction, as Flyway runs it: SET LOCAL only means anything there.
            c.setAutoCommit(false);
            s.execute(migration());
            c.commit();
            c.setAutoCommit(true);

            s.execute(migration());   // guarded: a repeat changes nothing

            // What the previous image's INSERT and UPDATE look like: no mention of the column.
            s.execute("INSERT INTO carts(id, status) VALUES ('" + inserted + "', 'ACTIVE')");
            s.execute("UPDATE carts SET status = 'CHECKED_OUT' WHERE id = '" + existing + "'");

            try (ResultSet rows = s.executeQuery("SELECT COUNT(*) FROM carts WHERE version = 0")) {
                rows.next();
                assertEquals(2, rows.getInt(1));
            }
        }
    }

    @Test
    void aFreshDatabaseWithNoCartsTableIsANoOp() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("DROP TABLE IF EXISTS carts");
            assertDoesNotThrow(() -> s.execute(migration()));
        }
    }
}
