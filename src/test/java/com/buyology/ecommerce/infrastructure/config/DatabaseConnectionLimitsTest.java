package com.buyology.ecommerce.infrastructure.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pins the limits on a database read and a database login, which live in docker-compose.app.yml where
 * nothing else would notice them going missing.
 *
 * <p>The outage of 2026-11-04 is why they exist. The second half of this class reproduces the part of
 * it that can be reproduced with no database at all: a server that goes silent during login.
 */
class DatabaseConnectionLimitsTest {

    private static final Path COMPOSE = Path.of("docker-compose.app.yml");
    private static final Path PROD_PROPERTIES = Path.of("src/main/resources/application-prod.properties");

    @SuppressWarnings("unchecked")
    private static Map<String, Object> app() throws IOException {
        Map<String, Object> compose = new Yaml().load(Files.readString(COMPOSE));
        return (Map<String, Object>) ((Map<String, Object>) compose.get("services")).get("app");
    }

    @SuppressWarnings("unchecked")
    private static String env(String name) throws IOException {
        return String.valueOf(((Map<String, Object>) app().get("environment")).get(name));
    }

    private static Map<String, String> query(String jdbcUrl) {
        return Arrays.stream(jdbcUrl.substring(jdbcUrl.indexOf('?') + 1).split("&"))
                .map(pair -> pair.split("=", 2))
                .collect(Collectors.toMap(pair -> pair[0], pair -> pair[1]));
    }

    private static long seconds(Map<String, String> query, String name) {
        assertTrue(query.containsKey(name), name + " is missing from the JDBC URL");
        return Long.parseLong(query.get(name));
    }

    private static Properties prodProperties() throws IOException {
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(PROD_PROPERTIES)) {
            properties.load(reader);
        }
        return properties;
    }

    @Test
    void theApplicationUrlLimitsEveryWayAReplyCanFailToArrive() throws IOException {
        Map<String, String> url = query(env("SPRING_DATASOURCE_URL"));

        assertEquals("true", url.get("tcpKeepAlive"));
        long connect = seconds(url, "connectTimeout");
        long login = seconds(url, "loginTimeout");
        long socket = seconds(url, "socketTimeout");
        assertTrue(connect > 0 && login > connect, "login includes the connect, so it must be the longer");
        assertTrue(socket > login, "a read must outlast a login, or a login can never use its budget");
        assertTrue(socket >= 300, "shorter needs evidence from log_min_duration_statement, not a guess");
    }

    @Test
    void flywayHasItsOwnConnectionWithALongerReadAndNothingElseDifferent() throws IOException {
        String application = env("SPRING_DATASOURCE_URL");
        String flyway = env("SPRING_FLYWAY_URL");
        Map<String, String> flywayQuery = query(flyway);

        assertTrue(seconds(flywayQuery, "socketTimeout") > seconds(query(application), "socketTimeout"),
                "a migration can sit behind a lock or rewrite a table in silence, and must not fail the boot");
        assertEquals(application.replaceAll("socketTimeout=\\d+", ""), flyway.replaceAll("socketTimeout=\\d+", ""),
                "same database and same other limits");
        // Boot connects with neither if these are missing: spring.flyway.url does not fall back to the
        // datasource's credentials, so the boot fails on a deploy and nowhere earlier.
        assertEquals(env("SPRING_DATASOURCE_USERNAME"), env("SPRING_FLYWAY_USER"));
        assertEquals(env("SPRING_DATASOURCE_PASSWORD"), env("SPRING_FLYWAY_PASSWORD"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void keepaliveFindsADeadPeerBeforeTheReadLimitWouldHave() throws IOException {
        Map<String, Object> sysctls = (Map<String, Object>) app().get("sysctls");
        long idle = Long.parseLong(String.valueOf(sysctls.get("net.ipv4.tcp_keepalive_time")));
        long interval = Long.parseLong(String.valueOf(sysctls.get("net.ipv4.tcp_keepalive_intvl")));
        long probes = Long.parseLong(String.valueOf(sysctls.get("net.ipv4.tcp_keepalive_probes")));

        assertTrue(idle + interval * probes < seconds(query(env("SPRING_DATASOURCE_URL")), "socketTimeout"));
    }

    @Test
    void noProductionPropertyOverridesTheLimits() throws IOException {
        Properties properties = prodProperties();

        assertEquals("${SPRING_DATASOURCE_URL}", properties.getProperty("spring.datasource.url"),
                "the URL must come straight from compose");
        assertNull(properties.getProperty("spring.flyway.url"));
        properties.stringPropertyNames().forEach(name -> assertFalse(
                name.startsWith("spring.datasource.hikari.data-source-properties"),
                name + " would be passed to the driver over the top of the URL"));
    }

    @Test
    void requestsStillGiveUpLongBeforeTheLoginLimit() throws IOException {
        long connectionTimeoutMillis = Long.parseLong(
                prodProperties().getProperty("spring.datasource.hikari.connection-timeout"));

        assertTrue(connectionTimeoutMillis < seconds(query(env("SPRING_DATASOURCE_URL")), "loginTimeout") * 1000,
                "a request waits for the pool, not for the login, so a long login must not lengthen its wait");
    }

    // ── A server that goes silent during login ───────────────────────────────

    private final List<Socket> logins = new CopyOnWriteArrayList<>();
    private ServerSocket silentServer;

    /** Answers the SSLRequest as a live Postgres would, then never replies again. */
    @BeforeEach
    void startSilentServer() throws IOException {
        silentServer = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread acceptor = new Thread(() -> {
            while (!silentServer.isClosed()) {
                try {
                    Socket client = silentServer.accept();
                    logins.add(client);
                    Thread reader = new Thread(() -> {
                        try {
                            InputStream in = client.getInputStream();
                            in.readNBytes(8);
                            client.getOutputStream().write('N');
                            client.getOutputStream().flush();
                            while (in.read() >= 0) { /* takes the startup message and says nothing */ }
                        } catch (IOException ignored) {
                            // The driver gave up, which is the point.
                        }
                    });
                    reader.setDaemon(true);
                    reader.start();
                } catch (IOException closed) {
                    return;
                }
            }
        });
        acceptor.setDaemon(true);
        acceptor.start();
    }

    @AfterEach
    void stopSilentServer() throws IOException {
        silentServer.close();
        for (Socket login : logins) login.close();
    }

    private String url(String query) {
        return "jdbc:postgresql://127.0.0.1:" + silentServer.getLocalPort() + "/buyology_production" + query;
    }

    @Test
    void loginTimeoutEndsASilentLogin() {
        long began = System.nanoTime();

        assertThrows(SQLException.class, () -> DriverManager.getConnection(url("?loginTimeout=1"), "u", "p").close());

        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - began) < 5);
    }

    @Test
    void socketTimeoutEndsASilentLoginToo() {
        // This is what ends the driver's own login thread, which loginTimeout abandons but cannot stop.
        long began = System.nanoTime();

        assertThrows(SQLException.class, () -> DriverManager.getConnection(url("?socketTimeout=1"), "u", "p").close());

        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - began) < 5);
    }

    @Test
    void hikariAloneDoesNotProtectTheThreadThatRefillsThePool() throws Exception {
        // Why the URL needs these limits at all. Hikari hands a 1s login timeout to DriverManager here,
        // but pgjdbc's own default of 0 wins, so with no limit in the URL the pool's single adder thread
        // sits in its first login for good and no later attempt is ever made. If a driver upgrade makes
        // this fail, the upgrade changed that, and the comment in the compose file needs revisiting.
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(url(""));
        config.setUsername("u");
        config.setPassword("p");
        config.setConnectionTimeout(500);
        config.setInitializationFailTimeout(-1);
        config.setMinimumIdle(1);
        config.setMaximumPoolSize(2);
        config.setPoolName("silent-login");
        try (HikariDataSource pool = new HikariDataSource(config)) {
            assertThrows(SQLException.class, () -> {
                try (Connection ignored = pool.getConnection()) { fail("nothing can log in here"); }
            });
            Thread.sleep(2_500);

            assertEquals(1, DriverManager.getLoginTimeout(), "Hikari did ask for a limit");
            assertEquals(1, logins.size(), "a limit that worked would have let a second login start by now");
        } finally {
            DriverManager.setLoginTimeout(0);
        }
    }
}
