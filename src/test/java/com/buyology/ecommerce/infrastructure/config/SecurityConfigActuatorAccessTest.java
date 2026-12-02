package com.buyology.ecommerce.infrastructure.config;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.autoconfigure.availability.AvailabilityHealthContributorAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.availability.AvailabilityProbesAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.endpoint.EndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.endpoint.web.WebEndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.health.HealthContributorAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.health.HealthEndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.metrics.JvmMetricsAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.metrics.export.prometheus.PrometheusMetricsExportAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.web.server.ManagementContextAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.web.servlet.ServletManagementContextAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.availability.ApplicationAvailabilityAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.LivenessState;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Who can read the actuator, proved through the real filter chain and real actuator endpoints.
 *
 * <p>{@code /actuator/prometheus} was public, on the reasoning that metrics are low-sensitivity. Its
 * labels turned out to carry customers' Google ID tokens. Only the repositories are mocked here: the
 * security rules, the JWT filter that turns a token into roles, and the endpoints themselves are the
 * production ones, so a rule that matches the wrong path, or a role that never reaches the context,
 * fails. The properties mirror application-prod.properties.
 *
 * <p>Superadmins only. {@code ROLE_ADMIN} is held by every staff account on a system role, so it is far
 * too wide a door for a page that has already leaked sign-in tokens.
 */
class SecurityConfigActuatorAccessTest {

    private static final String ADMIN = "admin-token";
    private static final String SUPERADMIN = "superadmin-token";
    private static final String CUSTOMER = "customer-token";
    private static final String STAFF = "staff-token";
    private static final String SUPPLIER = "supplier-token";

    @Configuration(proxyBeanMethods = false)
    static class Repositories {
        final TokenService tokens = mock(TokenService.class);
        final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
        final UserRepository users = mock(UserRepository.class);
        final UserRoleRepository roles = mock(UserRoleRepository.class);

        Repositories() {
            account(ADMIN, Users.UserType.ADMIN, "dashboard", List.of());
            account(SUPERADMIN, Users.UserType.ADMIN, "dashboard", List.of("SUPERADMIN"));
            account(CUSTOMER, Users.UserType.CUSTOMER, "storefront", List.of());
            account(STAFF, Users.UserType.ADMIN, "dashboard", List.of("STORE_ADMIN"));
            account(SUPPLIER, Users.UserType.ADMIN, "dashboard", List.of("SUPPLIER"));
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
    }

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withUserConfiguration(Repositories.class, SecurityConfig.class)
            .withConfiguration(AutoConfigurations.of(
                    JacksonAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class,
                    DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class,
                    SecurityAutoConfiguration.class,
                    MetricsAutoConfiguration.class, CompositeMeterRegistryAutoConfiguration.class,
                    JvmMetricsAutoConfiguration.class, PrometheusMetricsExportAutoConfiguration.class,
                    EndpointAutoConfiguration.class, WebEndpointAutoConfiguration.class,
                    HealthContributorAutoConfiguration.class, HealthEndpointAutoConfiguration.class,
                    ApplicationAvailabilityAutoConfiguration.class,
                    AvailabilityHealthContributorAutoConfiguration.class, AvailabilityProbesAutoConfiguration.class,
                    ManagementContextAutoConfiguration.class, ServletManagementContextAutoConfiguration.class))
            .withPropertyValues(
                    "app.cors.allowed-origins=https://dashboard.buyology.online",
                    "management.endpoints.web.exposure.include=health,prometheus",
                    "management.endpoint.health.probes.enabled=true",
                    "management.endpoint.health.show-details=never");

    private interface Check {
        void against(MockMvc mvc) throws Exception;
    }

    private void withApp(Check check) {
        runner.run(context -> {
            // What SpringApplication publishes as it starts, which this runner does not.
            AvailabilityChangeEvent.publish(context, LivenessState.CORRECT);
            AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
            MockMvc mvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext) context)
                    .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
                    .build();
            check.against(mvc);
        });
    }

    private static MockHttpServletResponse call(MockMvc mvc, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse();
    }

    private static MockHttpServletRequestBuilder as(String token, String path) {
        return get(path).header("Authorization", "Bearer " + token);
    }

    private static void assertRefused(MockHttpServletResponse response, String who) throws Exception {
        assertEquals(403, response.getStatus(), who);
        assertFalse(response.getContentAsString().contains("jvm_"), who + " was served metrics");
    }

    @Test
    void anonymousRequestsAreRefusedTheMetrics() {
        withApp(mvc -> {
            assertRefused(call(mvc, get("/actuator/prometheus")), "anonymous");
            // Actuator also answers on a trailing slash, which a rule for the exact path would miss.
            assertRefused(call(mvc, get("/actuator/prometheus/")), "anonymous, trailing slash");
            assertRefused(call(mvc, get("/actuator")), "anonymous, endpoint index");
        });
    }

    @Test
    void aSignedInCustomerIsRefusedTheMetrics() {
        withApp(mvc -> {
            assertRefused(call(mvc, as(CUSTOMER, "/actuator/prometheus")), "customer");
            assertRefused(call(mvc, as(CUSTOMER, "/actuator/prometheus/")), "customer, trailing slash");
        });
    }

    @Test
    void aSuperadminCanReadTheMetrics() {
        withApp(mvc -> {
            MockHttpServletResponse response = call(mvc, as(SUPERADMIN, "/actuator/prometheus"));
            assertEquals(200, response.getStatus());
            assertTrue(response.getContentAsString().contains("jvm_"));
        });
    }

    @Test
    void nobodyBelowSuperadminCanReadTheMetrics() {
        withApp(mvc -> {
            for (String token : List.of(ADMIN, STAFF, SUPPLIER)) {
                assertRefused(call(mvc, as(token, "/actuator/prometheus")), token);
                assertRefused(call(mvc, as(token, "/actuator/prometheus/")), token + ", trailing slash");
                assertRefused(call(mvc, as(token, "/actuator")), token + ", endpoint index");
            }
        });
    }

    @Test
    void aRefusedAnonymousRequestOpensNoServerSession() {
        withApp(mvc -> {
            for (String path : List.of("/actuator/prometheus", "/actuator", "/api/admin/users", "/")) {
                var result = mvc.perform(get(path)).andReturn();
                assertEquals(403, result.getResponse().getStatus(), path);
                // The request cache used to save every refused request in a new HttpSession, which
                // answered with a JSESSIONID and sat in memory for 30 minutes.
                assertNull(result.getRequest().getSession(false), path + " created a session");
                String setCookie = String.join(";", result.getResponse().getHeaders("Set-Cookie"));
                assertFalse(setCookie.contains("JSESSIONID"), path + " set " + setCookie);
            }
        });
    }

    @Test
    void healthStaysPublicAndShowsNoComponentDetails() {
        withApp(mvc -> {
            for (String path : List.of("/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness")) {
                MockHttpServletResponse response = call(mvc, get(path));
                assertEquals(200, response.getStatus(), path);
                assertTrue(response.getContentAsString().contains("\"status\":\"UP\""), path);
                assertFalse(response.getContentAsString().contains("components"), path);
            }
        });
    }
}
