package com.buyology.ecommerce.infrastructure.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/**
 * Bounds the body of the public payment and courier callbacks, which anyone can post to with no login:
 * the two webhooks, and the browser-return confirmation beside them, which binds its JSON into a map
 * before its signature is looked at.
 *
 * <p>It has to be a filter, ahead of everything else. A controller cannot do this: a form POST is
 * parsed by Tomcat for the first {@code @RequestParam}, up to {@code max-http-form-post-size} (250 MB
 * here, for the upload endpoints), and a multipart POST is spooled by the DispatcherServlet, both
 * before any handler runs. All three take JSON, and neither form ever worked on them, so those
 * content types are refused outright and everything else is read here, bounded, and handed on.
 *
 * <p>The default of 64 KiB is about ten times a full Paymob callback, which is a few kilobytes and
 * does not grow with the basket. See {@code WebhookBodyCapTest}. It is a setting because a cap that
 * turns out too low refuses real deliveries, and raising it must not need a release.
 *
 * <p>Ordered after the request metrics filter, so a refused delivery still shows in the metrics.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class WebhookBodyLimitFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(WebhookBodyLimitFilter.class);
    private static final Set<String> WEBHOOK_PATHS = Set.of(
            "/api/payments/webhook", "/api/quiqup/webhook", "/api/payments/confirm-redirect",
            "/api/payments/stripe/webhook");

    static final int DEFAULT_MAX_BODY_BYTES = 65_536;

    private final int maxBodyBytes;

    public WebhookBodyLimitFilter(@Value("${webhook.max-body-bytes:65536}") int maxBodyBytes) {
        // 0 means "no limit" on the settings beside this one, so it is a natural thing to try in an
        // incident, and taken literally it would refuse every payment callback with only a WARN to show
        // for it. The largest int cannot work either: the read below asks for one byte more.
        boolean usable = maxBodyBytes > 0 && maxBodyBytes < Integer.MAX_VALUE;
        if (!usable) {
            log.warn("[WEBHOOK] webhook.max-body-bytes={} cannot work; using the default of {}",
                    maxBodyBytes, DEFAULT_MAX_BODY_BYTES);
        }
        this.maxBodyBytes = usable ? maxBodyBytes : DEFAULT_MAX_BODY_BYTES;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // The path Spring routes on, not the raw URI: /api/payments/w%65bhook reaches the same handler,
        // and the controllers read whatever this lets through without a limit of their own.
        return !WEBHOOK_PATHS.contains(RateLimitingFilter.routingPath(request));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String contentType = request.getContentType() == null
                ? "" : request.getContentType().toLowerCase(Locale.ROOT);
        if (contentType.startsWith("application/x-www-form-urlencoded") || contentType.startsWith("multipart/")) {
            log.warn("[WEBHOOK] Refused a form body on {}", request.getRequestURI());
            response.setStatus(HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE);
            return;
        }
        // A chunked request declares no length, so the read below is the check that counts.
        if (request.getContentLengthLong() > maxBodyBytes) {
            refuseOversize(request, response);
            return;
        }
        byte[] body = request.getInputStream().readNBytes(maxBodyBytes + 1);
        if (body.length > maxBodyBytes) {
            refuseOversize(request, response);
            return;
        }
        filterChain.doFilter(new BufferedBodyRequest(request, body), response);
    }

    private void refuseOversize(HttpServletRequest request, HttpServletResponse response) {
        log.warn("[WEBHOOK] Refused a body over {} bytes on {}", maxBodyBytes, request.getRequestURI());
        response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
    }

    /** Serves the bytes already read, exactly as received: the signatures cover them. */
    private static final class BufferedBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;

        BufferedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override public int read() { return in.read(); }
                @Override public int read(byte[] b, int off, int len) { return in.read(b, off, len); }
                @Override public boolean isFinished() { return in.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException("the body is already in memory");
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
