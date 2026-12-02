package com.buyology.ecommerce.infrastructure.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Gives every request an id, logged with every line it causes and echoed back in {@code X-Request-Id}.
 *
 * <p>nginx sets the header from {@code $request_id} and HAProxy passes it on, so one id ties the access
 * log, these logs and what the caller saw. The ECS console format writes MDC values as fields, so the
 * id appears as {@code requestId} on each line without any change to the log calls.
 *
 * <p>A header value is taken only when it is 8 to 64 letters, digits and dashes. Anything else, a log
 * injection attempt included, is replaced with a fresh id rather than written into the logs.
 *
 * <p>First in the chain (after character encoding), so the security filters' lines carry it too. It also
 * runs on error and async dispatches, reusing the id it gave the request, so the error page's lines match.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class RequestIdFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Request-Id";
    public static final String MDC_KEY = "requestId";

    private static final Pattern ACCEPTED = Pattern.compile("^[A-Za-z0-9-]{8,64}$");
    private static final String ATTRIBUTE = RequestIdFilter.class.getName() + ".id";

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String id = requestId(request);
        request.setAttribute(ATTRIBUTE, id);
        response.setHeader(HEADER, id);
        MDC.put(MDC_KEY, id);
        try {
            filterChain.doFilter(request, response);
        } finally {
            // Tomcat reuses the thread for the next request, which must not inherit this id.
            MDC.remove(MDC_KEY);
        }
    }

    private static String requestId(HttpServletRequest request) {
        Object given = request.getAttribute(ATTRIBUTE);
        if (given instanceof String id) {
            return id;
        }
        String header = request.getHeader(HEADER);
        if (header != null && ACCEPTED.matcher(header).matches()) {
            return header;
        }
        return UUID.randomUUID().toString();
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }
}
