package com.buyology.ecommerce.infrastructure.config;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.monitor.MonitorAuditController;
import com.buyology.ecommerce.monitor.MonitorAuditFeed;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.Filter;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.actuate.autoconfigure.amqp.RabbitHealthContributorAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.availability.AvailabilityHealthContributorAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.availability.AvailabilityProbesAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.data.redis.RedisHealthContributorAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.elasticsearch.ElasticsearchRestHealthContributorAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.endpoint.EndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.endpoint.web.WebEndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.health.HealthContributorAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.health.HealthEndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.jdbc.DataSourceHealthContributorAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.metrics.JvmMetricsAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.metrics.export.prometheus.PrometheusMetricsExportAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.ssl.SslHealthContributorAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.system.DiskSpaceHealthContributorAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.web.server.ManagementContextAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.web.servlet.ServletManagementContextAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.availability.ApplicationAvailabilityAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.ssl.SslAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.LivenessState;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * What the monitor token opens, proved through the real filter chain, the real actuator and the real
 * health auto-configuration for the database, Redis, RabbitMQ and Elasticsearch (their clients are
 * mocks, so those components report DOWN, which is fine: the names and who sees them are the point).
 * The properties mirror application-prod.properties.
 *
 * <p>The token gives {@code ROLE_MONITOR} on the metrics, the health endpoint and the audit feed only.
 * On every other path it is an unknown bearer value. Health details go to the monitor and nobody else,
 * and the actuator's response cache must never hand the detailed answer to an anonymous caller.
 */
@ExtendWith(OutputCaptureExtension.class)
class SecurityConfigMonitorAccessTest {

    private static final String TOKEN = "sentinel-chain-test-token-0123456789abcdef";
    private static final String SUPERADMIN = "superadmin-token";
    private static final String CUSTOMER = "customer-token";
    private static final ObjectMapper JSON = new ObjectMapper();

    @Configuration(proxyBeanMethods = false)
    static class Repositories {
        final TokenService tokens = mock(TokenService.class);
        final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
        final UserRepository users = mock(UserRepository.class);
        final UserRoleRepository roles = mock(UserRoleRepository.class);
        final MonitorAuditFeed feed = mock(MonitorAuditFeed.class);

        Repositories() {
            account(SUPERADMIN, Users.UserType.ADMIN, "dashboard", List.of("SUPERADMIN"));
            account(CUSTOMER, Users.UserType.CUSTOMER, "storefront", List.of());
            when(feed.page(any(), any(), anyInt())).thenReturn(new MonitorAuditFeed.Page(List.of(), null));
        }

        private void account(String token, Users.UserType type, String audience, List<String> roleNames) {
            UUID credentialId = UUID.randomUUID();
            UUID userId = UUID.randomUUID();
            AuthCredentials credential = new AuthCredentials();
            credential.setId(credentialId);
            credential.setUserId(userId);
            credential.setIsActive(true);
            Users user = new Users();
            user.setId(userId);
            user.setUserType(type);
            user.setStatus("ACTIVE");
            when(tokens.validateAccessToken(token)).thenReturn(true);
            when(tokens.getAuthCredentialId(token)).thenReturn(credentialId);
            when(tokens.getAudience(token)).thenReturn(audience);
            when(credentials.findById(credentialId)).thenReturn(Optional.of(credential));
            when(users.findById(userId)).thenReturn(Optional.of(user));
            when(roles.findRoleNamesByUserId(userId)).thenReturn(roleNames);
        }

        @Bean TokenService tokenService() { return tokens; }
        @Bean AuthCredentialRepository authCredentialRepository() { return credentials; }
        @Bean UserRepository userRepository() { return users; }
        @Bean UserRoleRepository userRoleRepository() { return roles; }
        @Bean RolePermissionRepository rolePermissionRepository() { return mock(RolePermissionRepository.class); }
        @Bean UserPermissionRepository userPermissionRepository() { return mock(UserPermissionRepository.class); }
        @Bean MonitorAuditFeed monitorAuditFeed() { return feed; }
        @Bean MonitorAuditController monitorAuditController(MonitorAuditFeed monitorAuditFeed) {
            return new MonitorAuditController(monitorAuditFeed);
        }
    }

    /** The clients the health indicators check. Each auto-configuration picks its bean up by type. */
    @Configuration(proxyBeanMethods = false)
    static class Backends {
        @Bean DataSource dataSource() { return mock(DataSource.class); }
        @Bean RedisConnectionFactory redisConnectionFactory() { return mock(RedisConnectionFactory.class); }
        @Bean RabbitTemplate rabbitTemplate() { return mock(RabbitTemplate.class); }
        @Bean RestClient elasticsearchRestClient() { return mock(RestClient.class); }
    }

    private static WebApplicationContextRunner runner(String... extraProperties) {
        List<String> properties = new ArrayList<>(List.of(
                "app.cors.allowed-origins=https://dashboard.buyology.online",
                "management.endpoints.web.exposure.include=health,prometheus",
                "management.endpoint.health.probes.enabled=true",
                "management.endpoint.health.show-components=when-authorized",
                "management.endpoint.health.show-details=never",
                "management.endpoint.health.roles=MONITOR",
                // Long enough that every call in a test lands inside one cache window.
                "management.endpoint.health.cache.time-to-live=30s"));
        properties.addAll(List.of(extraProperties));
        return new WebApplicationContextRunner()
                .withUserConfiguration(Repositories.class, Backends.class, SecurityConfig.class)
                .withConfiguration(AutoConfigurations.of(
                        JacksonAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class,
                        DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class,
                        SecurityAutoConfiguration.class, SslAutoConfiguration.class,
                        MetricsAutoConfiguration.class, CompositeMeterRegistryAutoConfiguration.class,
                        JvmMetricsAutoConfiguration.class, PrometheusMetricsExportAutoConfiguration.class,
                        EndpointAutoConfiguration.class, WebEndpointAutoConfiguration.class,
                        HealthContributorAutoConfiguration.class, HealthEndpointAutoConfiguration.class,
                        DataSourceHealthContributorAutoConfiguration.class,
                        RedisHealthContributorAutoConfiguration.class,
                        RabbitHealthContributorAutoConfiguration.class,
                        ElasticsearchRestHealthContributorAutoConfiguration.class,
                        DiskSpaceHealthContributorAutoConfiguration.class,
                        SslHealthContributorAutoConfiguration.class,
                        ApplicationAvailabilityAutoConfiguration.class,
                        AvailabilityHealthContributorAutoConfiguration.class, AvailabilityProbesAutoConfiguration.class,
                        ManagementContextAutoConfiguration.class, ServletManagementContextAutoConfiguration.class))
                .withPropertyValues(properties.toArray(String[]::new));
    }

    private interface Check {
        void against(MockMvc mvc) throws Exception;
    }

    private static void withApp(WebApplicationContextRunner runner, Check check) {
        runner.run(context -> {
            assertNull(context.getStartupFailure(), () -> String.valueOf(context.getStartupFailure()));
            AvailabilityChangeEvent.publish(context, LivenessState.CORRECT);
            AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
            MockMvc mvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext) context)
                    .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
                    .build();
            check.against(mvc);
        });
    }

    private static void withMonitor(Check check) {
        withApp(runner("app.monitor.token=" + TOKEN), check);
    }

    private static MockHttpServletResponse call(MockMvc mvc, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse();
    }

    private static MockHttpServletRequestBuilder as(String bearer, String path) {
        return get(path).header("Authorization", "Bearer " + bearer);
    }

    private static JsonNode body(MockHttpServletResponse response) throws Exception {
        return JSON.readTree(response.getContentAsString());
    }

    private static List<String> componentNames(MockHttpServletResponse response) throws Exception {
        List<String> names = new ArrayList<>();
        body(response).path("components").fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static void assertStatusOnly(MockHttpServletResponse response, String who) throws Exception {
        JsonNode health = body(response);
        assertTrue(health.has("status"), who);
        assertFalse(health.has("components"), who + " was shown the components");
        assertFalse(response.getContentAsString().contains("details"), who + " was shown details");
    }

    // ── Metrics ──────────────────────────────────────────────────────────────

    @Test
    void theMonitorTokenReadsTheMetrics() {
        withMonitor(mvc -> {
            MockHttpServletResponse response = call(mvc, as(TOKEN, "/actuator/prometheus"));
            assertEquals(200, response.getStatus());
            assertTrue(response.getContentAsString().contains("jvm_"));
        });
    }

    @Test
    void aSuperadminStillReadsTheMetricsAndOthersStillCannot() {
        withMonitor(mvc -> {
            assertEquals(200, call(mvc, as(SUPERADMIN, "/actuator/prometheus")).getStatus());
            assertEquals(403, call(mvc, as(CUSTOMER, "/actuator/prometheus")).getStatus());
            assertEquals(403, call(mvc, get("/actuator/prometheus")).getStatus());
        });
    }

    @Test
    void aWrongTokenReadsNothing() {
        withMonitor(mvc -> {
            String wrong = TOKEN.substring(0, TOKEN.length() - 1) + "0";
            assertEquals(403, call(mvc, as(wrong, "/actuator/prometheus")).getStatus());
            assertEquals(403, call(mvc, as(wrong, "/internal/monitor/audit-events")).getStatus());
            assertStatusOnly(call(mvc, as(wrong, "/actuator/health")), "a wrong token");
        });
    }

    // ── Everything else ──────────────────────────────────────────────────────

    @Test
    void onEveryOtherPathTheTokenGivesNothing() {
        withMonitor(mvc -> {
            for (String path : List.of("/api/admin/users", "/api/orders/mine", "/api/users/me",
                    "/actuator", "/actuator/prometheus/", "/actuator/env", "/actuator/heapdump",
                    "/internal/other", "/")) {
                assertEquals(403, call(mvc, as(TOKEN, path)).getStatus(), path);
            }
        });
    }

    // ── Health ───────────────────────────────────────────────────────────────

    @Test
    void theMonitorSeesTheComponentsSentinelExpects() {
        withMonitor(mvc -> {
            MockHttpServletResponse response = call(mvc, as(TOKEN, "/actuator/health"));
            List<String> names = componentNames(response);
            for (String expected : List.of("db", "redis", "rabbit", "elasticsearch")) {
                assertTrue(names.contains(expected), expected + " missing from " + names);
            }
            for (String name : names) {
                assertTrue(body(response).path("components").path(name).has("status"), name);
            }
            // Status only: a failing component's details can name internal hosts.
            assertFalse(response.getContentAsString().contains("details"), "the monitor was shown details");
        });
    }

    @Test
    void anAnonymousCallerStillSeesOnlyTheStatusEvenRightAfterTheMonitor() {
        withMonitor(mvc -> {
            assertStatusOnly(call(mvc, get("/actuator/health")), "anonymous, first");
            assertFalse(componentNames(call(mvc, as(TOKEN, "/actuator/health"))).isEmpty());
            // Inside the same 30 s cache window: the cache is keyed on the caller, so no detail leaks.
            assertStatusOnly(call(mvc, get("/actuator/health")), "anonymous, after the monitor");
            assertStatusOnly(call(mvc, get("/actuator/health/readiness")), "anonymous readiness");
            assertStatusOnly(call(mvc, get("/actuator/health/liveness")), "anonymous liveness");
            assertFalse(componentNames(call(mvc, as(TOKEN, "/actuator/health"))).isEmpty(), "monitor again");
        });
    }

    @Test
    void healthDetailsAreForTheMonitorAloneNotForSuperadmins() {
        withMonitor(mvc -> {
            assertFalse(componentNames(call(mvc, as(TOKEN, "/actuator/health"))).isEmpty());
            assertStatusOnly(call(mvc, as(SUPERADMIN, "/actuator/health")), "superadmin");
            assertStatusOnly(call(mvc, as(CUSTOMER, "/actuator/health")), "customer");
        });
    }

    // ── The audit feed ───────────────────────────────────────────────────────

    @Test
    void theAuditFeedIsForTheMonitorOnly() {
        withMonitor(mvc -> {
            MockHttpServletResponse response = call(mvc, as(TOKEN, "/internal/monitor/audit-events"));
            assertEquals(200, response.getStatus());
            assertTrue(body(response).has("events"));
            assertTrue(body(response).has("next"));

            assertEquals(403, call(mvc, get("/internal/monitor/audit-events")).getStatus(), "anonymous");
            assertEquals(403, call(mvc, as(SUPERADMIN, "/internal/monitor/audit-events")).getStatus(), "superadmin");
            assertEquals(403, call(mvc, as(CUSTOMER, "/internal/monitor/audit-events")).getStatus(), "customer");
            // Anything else under /internal is refused even to the monitor.
            assertEquals(403, call(mvc, as(TOKEN, "/internal/other")).getStatus());
        });
    }

    // ── No token configured ──────────────────────────────────────────────────

    @Test
    void withNoTokenConfiguredNothingChanges() {
        withApp(runner(), mvc -> {
            assertEquals(403, call(mvc, as(TOKEN, "/actuator/prometheus")).getStatus());
            assertEquals(403, call(mvc, as(TOKEN, "/internal/monitor/audit-events")).getStatus());
            assertStatusOnly(call(mvc, as(TOKEN, "/actuator/health")), "a token while none is configured");
            assertStatusOnly(call(mvc, get("/actuator/health")), "anonymous");
            assertEquals(200, call(mvc, as(SUPERADMIN, "/actuator/prometheus")).getStatus());
        });
    }

    @Test
    void aShortTokenStopsTheStartUpWithAClearMessage() {
        String shortToken = "too-short-monitor-token";
        runner("app.monitor.token=" + shortToken).run(context -> {
            Throwable failure = context.getStartupFailure();
            assertNotNull(failure, "the app started with a short monitor token");
            StringBuilder messages = new StringBuilder();
            for (Throwable t = failure; t != null; t = t.getCause()) {
                messages.append(t.getMessage()).append('\n');
            }
            assertTrue(messages.toString().contains("MONITOR_TOKEN (app.monitor.token) must be at least 32 characters"),
                    messages.toString());
            assertFalse(messages.toString().contains(shortToken), "the error repeats the token");
        });
    }

    // ── Never logged ─────────────────────────────────────────────────────────

    @Test
    void neitherTheTokenNorItsDigestReachesTheLog(CapturedOutput output) throws Exception {
        String digest = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(TOKEN.getBytes(StandardCharsets.UTF_8)));
        withMonitor(mvc -> {
            call(mvc, as(TOKEN, "/actuator/prometheus"));
            call(mvc, as(TOKEN, "/actuator/health"));
            call(mvc, as(TOKEN, "/internal/monitor/audit-events"));
            call(mvc, as(TOKEN, "/api/admin/users"));
            call(mvc, as(TOKEN + "0", "/actuator/prometheus"));
        });
        assertFalse(output.getAll().contains(TOKEN), "the token was logged");
        assertFalse(output.getAll().contains(digest), "the token's digest was logged");
    }
}
