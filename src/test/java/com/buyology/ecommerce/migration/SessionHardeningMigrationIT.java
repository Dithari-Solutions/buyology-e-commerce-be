package com.buyology.ecommerce.migration;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.EmailOtp;
import com.buyology.ecommerce.auth.domain.MfaCredential;
import com.buyology.ecommerce.auth.domain.RefreshToken;
import com.buyology.ecommerce.auth.domain.RefreshToken.RevokeReason;
import com.buyology.ecommerce.auth.repository.EmailOtpRepository;
import com.buyology.ecommerce.auth.repository.MfaCredentialRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRevocation;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.hibernate.SessionFactory;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

/**
 * V77 and V78 against tables shaped as Hibernate made them, holding rows from before the columns, and
 * then the new queries run for real on that schema.
 *
 * <p>Those queries are the part unit tests can only mock: the guess count and the time step depend on
 * one UPDATE being atomic, and the session rules on what these statements actually match. The tables
 * are the production shape because no migration ever created them.
 */
@Testcontainers
class SessionHardeningMigrationIT {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    private static final UUID LEGACY_CREDENTIAL = UUID.randomUUID();
    private static final UUID LEGACY_TOKEN = UUID.randomUUID();
    private static StandardServiceRegistry registry;
    private static SessionFactory sessions;

    private static Connection connect() throws Exception {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }

    private static Flyway flyway() {
        return Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .baselineOnMigrate(true)
                .baselineVersion("76")
                .target("78")
                .locations("classpath:db/migration")
                .load();
    }

    @BeforeAll
    static void migrateATableSetFromBeforeTheColumns() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("""
                    CREATE TABLE auth_credentials (
                        id uuid PRIMARY KEY, user_id uuid NOT NULL, email varchar(255), password_hash varchar(255),
                        phone_number varchar(255), phone_verified boolean NOT NULL DEFAULT false,
                        provider varchar(255) NOT NULL, provider_user_id varchar(255), access_token varchar(255),
                        refresh_token varchar(255), is_active boolean NOT NULL,
                        created_at timestamp(6) with time zone NOT NULL, updated_at timestamp(6) with time zone)""");
            s.execute("""
                    CREATE TABLE refresh_tokens (
                        id uuid PRIMARY KEY, auth_id uuid NOT NULL REFERENCES auth_credentials(id),
                        token varchar(255) NOT NULL UNIQUE, expires_at timestamp(6) with time zone NOT NULL,
                        revoked boolean NOT NULL, device_info varchar(500), client_type varchar(20),
                        created_at timestamp(6) with time zone NOT NULL, updated_at timestamp(6) with time zone NOT NULL)""");
            s.execute("""
                    CREATE TABLE email_otp (
                        id uuid PRIMARY KEY, email varchar(255) NOT NULL, type varchar(20) NOT NULL,
                        password_hash varchar(255) NOT NULL, first_name varchar(100), last_name varchar(100),
                        phone_number varchar(32), otp_code varchar(6) NOT NULL,
                        expires_at timestamp(6) with time zone NOT NULL, used boolean NOT NULL, attempts integer NOT NULL,
                        created_at timestamp(6) with time zone NOT NULL)""");
            s.execute("""
                    CREATE TABLE mfa_credentials (
                        id uuid PRIMARY KEY, user_id uuid NOT NULL UNIQUE, secret_encrypted varchar(512) NOT NULL,
                        enabled boolean NOT NULL, created_at timestamp(6) with time zone NOT NULL,
                        confirmed_at timestamp(6) with time zone, updated_at timestamp(6) with time zone)""");
            s.execute("INSERT INTO auth_credentials (id, user_id, provider, is_active, created_at) "
                    + "VALUES ('" + LEGACY_CREDENTIAL + "', gen_random_uuid(), 'LOCAL', true, now())");
            s.execute("INSERT INTO refresh_tokens (id, auth_id, token, expires_at, revoked, created_at, updated_at) "
                    + "VALUES ('" + LEGACY_TOKEN + "', '" + LEGACY_CREDENTIAL + "', 'legacy', now() + interval '1 day', "
                    + "false, now(), now())");
        }

        MigrateResult first = flyway().migrate();
        assertTrue(first.success);
        assertEquals(2, first.migrationsExecuted, "only V77 and V78 are pending after a V76 baseline");
        assertEquals(0, flyway().migrate().migrationsExecuted, "re-running must not re-apply them");

        // Hibernate's validate is production's ddl-auto, so this is the boot of the new image.
        registry = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.JAKARTA_JDBC_URL, postgres.getJdbcUrl())
                .applySetting(AvailableSettings.JAKARTA_JDBC_USER, postgres.getUsername())
                .applySetting(AvailableSettings.JAKARTA_JDBC_PASSWORD, postgres.getPassword())
                .applySetting(AvailableSettings.HBM2DDL_AUTO, "validate")
                .applySetting(AvailableSettings.POOL_SIZE, "50") // room for the parallel tests below
                .build();
        sessions = new MetadataSources(registry)
                .addAnnotatedClass(AuthCredentials.class)
                .addAnnotatedClass(RefreshToken.class)
                .addAnnotatedClass(EmailOtp.class)
                .addAnnotatedClass(MfaCredential.class)
                .buildMetadata()
                .buildSessionFactory();
    }

    @AfterAll
    static void closeSessions() {
        if (sessions != null) sessions.close();
        if (registry != null) StandardServiceRegistryBuilder.destroy(registry);
    }

    private static String jpql(Class<?> repository, String method) {
        return Arrays.stream(repository.getDeclaredMethods())
                .filter(m -> m.getName().equals(method))
                .map(m -> m.getAnnotation(Query.class).value())
                .findFirst().orElseThrow();
    }

    private static int update(String jpql, Object... namesAndValues) {
        return sessions.fromTransaction(session -> {
            var query = session.createMutationQuery(jpql);
            for (int i = 0; i < namesAndValues.length; i += 2) {
                query.setParameter((String) namesAndValues[i], namesAndValues[i + 1]);
            }
            return query.executeUpdate();
        });
    }

    private static int concurrently(int callers, Callable<Integer> call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                results.add(pool.submit(call));
            }
            int total = 0;
            for (Future<Integer> result : results) {
                total += result.get();
            }
            return total;
        } finally {
            pool.shutdownNow();
        }
    }

    private static AuthCredentials newCredential() {
        AuthCredentials credential = new AuthCredentials();
        credential.setUserId(UUID.randomUUID());
        credential.setProvider("LOCAL");
        credential.setIsActive(true);
        credential.setPhoneVerified(false);
        sessions.inTransaction(session -> session.persist(credential));
        return credential;
    }

    private static RefreshToken newToken(AuthCredentials credential, UUID family, boolean revoked, RevokeReason reason) {
        RefreshToken token = new RefreshToken(credential, UUID.randomUUID().toString(),
                Instant.now().plusSeconds(3600), "device");
        token.setFamilyId(family);
        if (revoked) {
            token.revoke(reason);
        }
        sessions.inTransaction(session -> session.persist(token));
        return token;
    }

    private static RefreshToken reload(RefreshToken token) {
        return sessions.fromTransaction(session -> session.find(RefreshToken.class, token.getId()));
    }

    @Test
    void aRowFromBeforeTheColumnsReadsAsLegacy() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT family_id, session_started_at, revoke_reason, token_version "
                     + "FROM refresh_tokens WHERE id = '" + LEGACY_TOKEN + "'")) {
            assertTrue(rs.next());
            assertNull(rs.getObject(1));
            assertNull(rs.getObject(2));
            assertNull(rs.getObject(3));
            assertNull(rs.getObject(4));
        }
        assertEquals(0, sessions.fromTransaction(s -> s.find(AuthCredentials.class, LEGACY_CREDENTIAL)).getTokenVersion());
    }

    @Test
    void thePreviousImageCanStillWriteRows() throws Exception {
        // What the old replica's inserts look like during the rolling deploy and after a rollback.
        try (Connection c = connect(); Statement s = c.createStatement()) {
            UUID credential = UUID.randomUUID();
            assertEquals(1, s.executeUpdate("INSERT INTO auth_credentials (id, user_id, provider, is_active, created_at) "
                    + "VALUES ('" + credential + "', gen_random_uuid(), 'LOCAL', true, now())"));
            assertEquals(1, s.executeUpdate("INSERT INTO refresh_tokens (id, auth_id, token, expires_at, revoked, created_at, updated_at) "
                    + "VALUES (gen_random_uuid(), '" + credential + "', '" + UUID.randomUUID() + "', now(), false, now(), now())"));
            assertEquals(1, s.executeUpdate("INSERT INTO email_otp (id, email, type, password_hash, otp_code, expires_at, used, attempts, created_at) "
                    + "VALUES (gen_random_uuid(), 'a@example.com', 'SIGNUP', '', '123456', now(), false, 0, now())"));
        }
    }

    @Test
    void theFamilyLookupHasItsIndexOnATableThatPredatesIt() throws Exception {
        // The entity declares it, and production runs validate, which never creates one.
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute("SET enable_seqscan = off"); // so a table this small still shows which plan is possible
            s.execute("PREPARE family_update(uuid) AS UPDATE refresh_tokens SET revoked = true WHERE family_id = $1");
            s.execute("SET plan_cache_mode = force_generic_plan");
            StringBuilder plan = new StringBuilder();
            try (ResultSet rs = s.executeQuery("EXPLAIN EXECUTE family_update('" + UUID.randomUUID() + "')")) {
                while (rs.next()) plan.append(rs.getString(1)).append('\n');
            }
            assertTrue(plan.toString().contains("idx_refresh_tokens_family"), plan.toString());
        }
    }

    private static int claim(RefreshToken token, UUID family) {
        return update(jpql(RefreshTokenRepository.class, "claimForRotation"), "token", token, "familyId", family,
                "sessionStartedAt", Instant.now(), "now", Instant.now());
    }

    @Test
    void aTokenCanBeClaimedOnceHoweverManyAskAtOnce() throws Exception {
        UUID family = UUID.randomUUID();
        RefreshToken token = newToken(newCredential(), null, false, null);

        assertEquals(1, concurrently(20, () -> claim(token, family)));

        RefreshToken claimed = reload(token);
        assertEquals(RevokeReason.ROTATED, claimed.getRevokeReason());
        assertEquals(family, claimed.getFamilyId());
        assertNotNull(claimed.getSessionStartedAt());
    }

    @Test
    void aClaimCannotWriteOverAResetsReason() {
        RefreshToken token = newToken(newCredential(), UUID.randomUUID(), true, RevokeReason.PASSWORD_RESET);

        assertEquals(0, claim(token, UUID.randomUUID()));

        assertEquals(RevokeReason.PASSWORD_RESET, reload(token).getRevokeReason());
    }

    @Test
    void aResetAndARotationRacingForOneTokenLeaveNoRotatedRowBehind() throws Exception {
        for (int round = 0; round < 20; round++) {
            AuthCredentials credential = newCredential();
            RefreshToken token = newToken(credential, UUID.randomUUID(), false, null);
            Instant now = Instant.now();

            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<Integer> rotation = pool.submit(() -> claim(token, token.getFamilyId()));
                pool.submit(() -> {
                    update(jpql(RefreshTokenRepository.class, "closeRotationGrace"),
                            "cred", credential, "reason", RevokeReason.PASSWORD_RESET, "now", now);
                    return update(jpql(RefreshTokenRepository.class, "revokeAllActiveByAuthCredential"),
                            "cred", credential, "reason", RevokeReason.PASSWORD_RESET, "now", now);
                }).get();
                rotation.get();
            } finally {
                pool.shutdownNow();
            }

            // A claim that came first and one that came second both end here: the reset has the last word.
            assertTrue(reload(token).isRevoked());
        }
    }

    @Test
    void theRevocationIsReadFromTheTableNotFromAnOpenSession() {
        RefreshToken token = newToken(newCredential(), UUID.randomUUID(), false, null);
        String read = jpql(RefreshTokenRepository.class, "findRevocation");

        sessions.inSession(session -> {
            RefreshToken held = session.find(RefreshToken.class, token.getId()); // a request's open session
            update(jpql(RefreshTokenRepository.class, "revokeFamily"), "familyId", token.getFamilyId(),
                    "reason", RevokeReason.LOGOUT, "now", Instant.now());

            assertNull(session.find(RefreshToken.class, token.getId()).getRevokeReason(), "the entity is stale");
            RefreshTokenRevocation current = session.createSelectionQuery(read, RefreshTokenRevocation.class)
                    .setParameter("token", held)
                    .getSingleResult();
            assertEquals(RevokeReason.LOGOUT, current.reason());
            assertNotNull(current.revokedAt());
        });
    }

    @Test
    void aFamilyRevocationCoversLiveAndJustRotatedTokensOnly() {
        AuthCredentials credential = newCredential();
        UUID family = UUID.randomUUID();
        RefreshToken live = newToken(credential, family, false, null);
        RefreshToken rotated = newToken(credential, family, true, RevokeReason.ROTATED);
        RefreshToken ended = newToken(credential, family, true, RevokeReason.PASSWORD_RESET);
        RefreshToken otherDevice = newToken(credential, UUID.randomUUID(), false, null);

        assertEquals(2, update(jpql(RefreshTokenRepository.class, "revokeFamily"),
                "familyId", family, "reason", RevokeReason.LOGOUT, "now", Instant.now()));

        assertTrue(reload(live).isRevoked());
        assertEquals(RevokeReason.LOGOUT, reload(live).getRevokeReason());
        assertEquals(RevokeReason.LOGOUT, reload(rotated).getRevokeReason(), "the grace must not survive a sign-out");
        assertEquals(RevokeReason.PASSWORD_RESET, reload(ended).getRevokeReason());
        assertFalse(reload(otherDevice).isRevoked());
    }

    @Test
    void endingACredentialsSessionsClosesTheGraceAndCountsOnlyLiveOnes() {
        AuthCredentials credential = newCredential();
        RefreshToken live = newToken(credential, UUID.randomUUID(), false, null);
        RefreshToken rotated = newToken(credential, UUID.randomUUID(), true, RevokeReason.ROTATED);
        RefreshToken someoneElses = newToken(newCredential(), UUID.randomUUID(), false, null);
        Instant now = Instant.now();

        update(jpql(RefreshTokenRepository.class, "closeRotationGrace"),
                "cred", credential, "reason", RevokeReason.PASSWORD_RESET, "now", now);
        int counted = update(jpql(RefreshTokenRepository.class, "revokeAllActiveByAuthCredential"),
                "cred", credential, "reason", RevokeReason.PASSWORD_RESET, "now", now);

        assertEquals(1, counted, "the dashboard reports this number as sessions signed out");
        assertEquals(RevokeReason.PASSWORD_RESET, reload(live).getRevokeReason());
        assertEquals(RevokeReason.PASSWORD_RESET, reload(rotated).getRevokeReason());
        assertFalse(reload(someoneElses).isRevoked());
    }

    @Test
    void aParallelBurstSpendsExactlyFiveGuesses() throws Exception {
        EmailOtp otp = new EmailOtp();
        otp.setEmail("burst@example.com");
        otp.setOtpCode("123456");
        otp.setExpiresAt(Instant.now().plusSeconds(600));
        sessions.inTransaction(session -> session.persist(otp));
        String claim = jpql(EmailOtpRepository.class, "claimAttempt");

        int claimed = concurrently(40, () -> update(claim, "id", otp.getId(), "maxAttempts", EmailOtp.MAX_ATTEMPTS));

        assertEquals(EmailOtp.MAX_ATTEMPTS, claimed);
        assertEquals(EmailOtp.MAX_ATTEMPTS,
                sessions.fromTransaction(s -> s.find(EmailOtp.class, otp.getId())).getAttempts());
    }

    @Test
    void aUsedCodeCannotBeClaimed() {
        EmailOtp otp = new EmailOtp();
        otp.setEmail("used@example.com");
        otp.setOtpCode("123456");
        otp.setUsed(true);
        otp.setExpiresAt(Instant.now().plusSeconds(600));
        sessions.inTransaction(session -> session.persist(otp));

        assertEquals(0, update(jpql(EmailOtpRepository.class, "claimAttempt"),
                "id", otp.getId(), "maxAttempts", EmailOtp.MAX_ATTEMPTS));
    }

    @Test
    void oneTimeStepCanBeSpentOnceHoweverManyAskAtOnce() throws Exception {
        MfaCredential mfa = new MfaCredential();
        mfa.setUserId(UUID.randomUUID());
        mfa.setSecretEncrypted("secret");
        mfa.setEnabled(true);
        sessions.inTransaction(session -> session.persist(mfa));
        String claim = jpql(MfaCredentialRepository.class, "claimTimeStep");

        assertEquals(1, concurrently(20, () -> update(claim, "id", mfa.getId(), "step", 100L)));

        assertEquals(0, update(claim, "id", mfa.getId(), "step", 99L), "an older step cannot follow a newer one");
        assertEquals(1, update(claim, "id", mfa.getId(), "step", 101L));
    }
}
