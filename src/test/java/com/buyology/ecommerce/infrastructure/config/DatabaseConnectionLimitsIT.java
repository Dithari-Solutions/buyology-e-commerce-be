package com.buyology.ecommerce.infrastructure.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.yaml.snakeyaml.Yaml;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The compose file's JDBC settings against a real Postgres, the driver and pool versions we ship, and
 * the environment variables exactly as compose names them.
 */
@Testcontainers
class DatabaseConnectionLimitsIT {

    private static final String PRODUCTION_DATABASE = "10.10.0.4:5432/buyology_production";

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    private static String here() {
        return postgres.getHost() + ":" + postgres.getFirstMappedPort() + "/" + postgres.getDatabaseName();
    }

    /** The compose environment, pointed at the test database and nothing else changed. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> composeEnvironment() throws Exception {
        Map<String, Object> compose = new Yaml().load(Files.readString(Path.of("docker-compose.app.yml")));
        Map<String, Object> app = (Map<String, Object>) ((Map<String, Object>) compose.get("services")).get("app");
        Map<String, Object> shipped = (Map<String, Object>) app.get("environment");
        Map<String, Object> environment = new HashMap<>();
        for (String name : shipped.keySet()) {
            if (name.startsWith("SPRING_DATASOURCE_") || name.startsWith("SPRING_FLYWAY_")) {
                environment.put(name, String.valueOf(shipped.get(name)).replace(PRODUCTION_DATABASE, here())
                        .replace("${DB_USERNAME}", postgres.getUsername())
                        .replace("${DB_PASSWORD}", postgres.getPassword()));
            }
        }
        return environment;
    }

    private static HikariDataSource pool(String query) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:postgresql://" + here() + query);
        config.setUsername(postgres.getUsername());
        config.setPassword(postgres.getPassword());
        config.setMaximumPoolSize(2);
        return new HikariDataSource(config);
    }

    @Test
    void theApplicationAndFlywayConnectWithTheShippedUrlsAndEachUsesItsOwn() throws Exception {
        Map<String, Object> environment = composeEnvironment();

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, FlywayAutoConfiguration.class))
                .withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                        new SystemEnvironmentPropertySource("compose-systemEnvironment", environment)))
                .withPropertyValues("spring.flyway.locations=classpath:db/none",
                        "spring.flyway.fail-on-missing-locations=false")
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    DataSource migrations = context.getBean(Flyway.class).getConfiguration().getDataSource();
                    assertEquals(environment.get("SPRING_FLYWAY_URL"), ((SimpleDriverDataSource) migrations).getUrl());
                    assertTrue(((SimpleDriverDataSource) migrations).getUrl().contains("socketTimeout=1800"));

                    HikariDataSource application = context.getBean(DataSource.class).unwrap(HikariDataSource.class);
                    assertEquals(environment.get("SPRING_DATASOURCE_URL"), application.getJdbcUrl());
                    try (Connection connection = application.getConnection()) {
                        assertEquals(300_000, connection.getNetworkTimeout(), "the pool must keep the URL's read limit");
                    }
                });
    }

    @Test
    void aStatementThatGoesSilentFailsAtTheLimitAndGivesItsConnectionBack() throws Exception {
        try (HikariDataSource pool = pool("?tcpKeepAlive=true&socketTimeout=1")) {
            long began = System.nanoTime();
            assertThrows(SQLException.class, () -> {
                try (Connection connection = pool.getConnection(); Statement statement = connection.createStatement()) {
                    statement.execute("SELECT pg_sleep(30)");
                }
            });
            assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - began) < 10);

            assertEquals(0, pool.getHikariPoolMXBean().getActiveConnections());
            try (Connection connection = pool.getConnection(); Statement statement = connection.createStatement();
                 ResultSet result = statement.executeQuery("SELECT 1")) {
                assertTrue(result.next(), "the pool must recover without a restart");
            }
        }
    }

    @Test
    void theLimitCountsSilenceOnOneReadNotTheLengthOfTheWholeJob() throws Exception {
        // Each statement fits inside the limit and together they do not, which is an export's shape.
        try (HikariDataSource pool = pool("?socketTimeout=1");
             Connection connection = pool.getConnection();
             Statement statement = connection.createStatement()) {
            long began = System.nanoTime();
            for (int i = 0; i < 4; i++) statement.execute("SELECT pg_sleep(0.4)");
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began) > 1_500);
        }
    }
}
