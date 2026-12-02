package com.buyology.ecommerce.infrastructure.filter;

import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.monitor.MonitorAuthentication;
import com.buyology.ecommerce.monitor.MonitorToken;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.repository.UserRepository;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * The monitor token opens the monitor paths and nothing else, and only when it is exactly right.
 * {@code SecurityConfigMonitorAccessTest} proves the same through the whole chain; this pins the edges.
 */
class MonitorTokenFilterTest {

    private static final String TOKEN = "sentinel-filter-test-token-0123456789abcdef";

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    /** What the rest of the chain sees after the filter has run. */
    private static Authentication run(MonitorToken token, String path, String authorization) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        AtomicReference<Authentication> seen = new AtomicReference<>();
        FilterChain chain = (req, res) -> seen.set(SecurityContextHolder.getContext().getAuthentication());
        new MonitorTokenFilter(token).doFilter(request, new MockHttpServletResponse(), chain);
        SecurityContextHolder.clearContext();
        return seen.get();
    }

    @Test
    void theRightTokenOnAMonitorPathGivesRoleMonitor() throws Exception {
        MonitorToken token = new MonitorToken(TOKEN);
        for (String path : List.of("/actuator/prometheus", "/actuator/health", "/actuator/health/readiness",
                "/actuator/health/liveness", "/internal/monitor/audit-events")) {
            Authentication auth = run(token, path, "Bearer " + TOKEN);
            assertInstanceOf(MonitorAuthentication.class, auth, path);
            assertTrue(auth.isAuthenticated(), path);
            assertEquals(List.of("ROLE_MONITOR"),
                    auth.getAuthorities().stream().map(Object::toString).toList(), path);
            assertNull(auth.getCredentials(), "the token is never kept on the request");
        }
    }

    @Test
    void theRightTokenOnAnyOtherPathGivesNothing() throws Exception {
        MonitorToken token = new MonitorToken(TOKEN);
        for (String path : List.of("/api/admin/users", "/api/orders/mine", "/actuator", "/actuator/env",
                "/actuator/prometheus/", "/actuator/prometheusx", "/actuator/healthz", "/internal/monitor",
                "/internal/monitorx/audit-events", "/internal/other", "/auth/signin", "/")) {
            assertNull(run(token, path, "Bearer " + TOKEN), path);
        }
    }

    @Test
    void aWrongTokenGivesNothing() throws Exception {
        MonitorToken token = new MonitorToken(TOKEN);
        for (String header : List.of(
                "Bearer " + TOKEN.substring(0, TOKEN.length() - 1) + "0",
                "Bearer " + TOKEN + "0",
                "Bearer " + TOKEN.toUpperCase(),
                "Bearer ",
                "bearer " + TOKEN,
                "Basic " + TOKEN,
                TOKEN)) {
            assertNull(run(token, "/actuator/prometheus", header), header);
        }
        assertNull(run(token, "/actuator/prometheus", null));
    }

    @Test
    void noTokenConfiguredMeansTheFilterDoesNothing() throws Exception {
        MonitorToken off = new MonitorToken("");
        assertNull(run(off, "/actuator/prometheus", "Bearer " + TOKEN));
        assertNull(run(off, "/internal/monitor/audit-events", "Bearer "));
    }

    @Test
    void theJwtFilterLeavesTheMonitorAloneAndNeverParsesItsToken() throws Exception {
        TokenService tokens = mock(TokenService.class);
        JwtAuthenticationFilter jwt = new JwtAuthenticationFilter(tokens, mock(AuthCredentialRepository.class),
                mock(UserRepository.class), mock(UserRoleRepository.class),
                mock(RolePermissionRepository.class), mock(UserPermissionRepository.class));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/actuator/prometheus");
        request.addHeader("Authorization", "Bearer " + TOKEN);
        AtomicReference<Authentication> seen = new AtomicReference<>();

        new MonitorTokenFilter(new MonitorToken(TOKEN)).doFilter(request, new MockHttpServletResponse(),
                (req, res) -> jwt.doFilter(req, res, (r2, s2) ->
                        seen.set(SecurityContextHolder.getContext().getAuthentication())));

        assertInstanceOf(MonitorAuthentication.class, seen.get(), "not rejected, not overwritten");
        // Not even a validation attempt, which would log a warning on every scrape.
        verifyNoInteractions(tokens);
    }
}
