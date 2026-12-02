package com.buyology.ecommerce.cart;

import com.buyology.ecommerce.cart.domain.Cart;
import jakarta.persistence.Version;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pins what makes V73 safe to run on the live table while the previous image is still serving.
 *
 * <p>{@code CartVersionMigrationIT} runs it against Postgres; this holds the shape of it in the unit
 * run, because the reasons are easy to lose in a later edit and only show up in production.
 */
class CartVersionMigrationTest {

    private static final Path V73 =
            Path.of("src/main/resources/db/migration/V73__cart_optimistic_version.sql");

    private static String sql() throws Exception {
        return Arrays.stream(Files.readString(V73).split("\n"))
                .filter(line -> !line.stripLeading().startsWith("--"))
                .reduce("", (a, b) -> a + "\n" + b)
                .toLowerCase(Locale.ROOT);
    }

    @Test
    void thePreviousImageCanStillInsertBecauseTheColumnHasADefault() throws Exception {
        // It does not know the column exists. NOT NULL with no DEFAULT would fail every new cart.
        assertTrue(sql().contains("add column if not exists version bigint not null default 0"), sql());
    }

    @Test
    void aFreshDatabaseIsLeftForHibernateToCreate() throws Exception {
        assertTrue(sql().contains("to_regclass('public.carts')"),
                "Flyway runs before Hibernate ddl-auto, so on a fresh database the table is not there yet");
    }

    @Test
    void itCannotQueueBehindALongTransactionAndHoldUpEveryCartRequest() throws Exception {
        assertTrue(sql().contains("set local lock_timeout"), sql());
    }

    @Test
    void itDoesNothingButAddTheColumn() throws Exception {
        String sql = sql();
        for (String forbidden : new String[]{"update ", "delete ", "drop ", "create index", "alter column"}) {
            assertFalse(sql.contains(forbidden), "not additive: " + forbidden);
        }
    }

    @Test
    void theEntityUsesAWrapperSoANewCartIsStillRecognisedAsNew() throws Exception {
        // Spring Data decides between persist and merge on a null version. A primitive 0 would send
        // every new cart down the merge path.
        var field = Cart.class.getDeclaredField("version");
        assertNotNull(field.getAnnotation(Version.class));
        assertEquals(Long.class, field.getType());
    }
}
