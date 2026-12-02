package com.buyology.ecommerce.infrastructure.filter;

import com.buyology.ecommerce.monitor.MonitorAuthentication;
import com.buyology.ecommerce.monitor.MonitorToken;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Turns the monitor token into {@code ROLE_MONITOR}, on the monitor paths and nowhere else.
 *
 * <p>Runs before {@link JwtAuthenticationFilter} in the security chain. The paths are the metrics, the
 * health endpoint and {@code /internal/monitor/**}; on any other path the token is just an unknown bearer
 * value and opens nothing, so a leaked token reads the monitor feed and cannot touch an account or an
 * order. The path is the one Spring routes on (decoded, as {@link RateLimitingFilter#routingPath} reads
 * it), so an encoded letter cannot move a request onto or off the list.
 *
 * <p>A value that does not match is left alone, without a log line: the JWT filter then treats it like
 * any other bearer value. Neither the token nor anything worked out from it is ever logged.
 */
public class MonitorTokenFilter extends OncePerRequestFilter {

    private static final String BEARER = "Bearer ";

    private final MonitorToken token;

    public MonitorTokenFilter(MonitorToken token) {
        this.token = token;
    }

    /** The only paths on which the monitor token counts. */
    static boolean isMonitorPath(String path) {
        return path.equals("/actuator/prometheus")
                || path.equals("/actuator/health")
                || path.startsWith("/actuator/health/")
                || path.startsWith("/internal/monitor/");
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !token.enabled() || !isMonitorPath(RateLimitingFilter.routingPath(request));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header != null && header.startsWith(BEARER) && token.matches(header.substring(BEARER.length()))) {
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(new MonitorAuthentication());
            SecurityContextHolder.setContext(context);
        }
        filterChain.doFilter(request, response);
    }
}
