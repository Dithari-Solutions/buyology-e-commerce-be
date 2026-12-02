package com.buyology.ecommerce.infrastructure.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The public webhooks must bound a body before anything reads it.
 *
 * <p>The limit cannot live in the controllers. A form POST is parsed by Tomcat for the first
 * {@code @RequestParam}, up to {@code max-http-form-post-size}, and a multipart POST is spooled by
 * the DispatcherServlet, both before any handler runs. So this filter sits in front of them.
 */
class WebhookBodyLimitFilterTest {

    private static final int CAP = 1024;

    private final WebhookBodyLimitFilter filter = new WebhookBodyLimitFilter(CAP);
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    private static MockHttpServletRequest post(String path, byte[] body, String contentType) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setContent(body);
        request.setContentType(contentType);
        return request;
    }

    /** A chunked request declares no length, so only reading it can show how long it is. */
    private static MockHttpServletRequest chunked(String path, byte[] body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path) {
            @Override public int getContentLength() { return -1; }
            @Override public long getContentLengthLong() { return -1; }
        };
        request.setContent(body);
        request.setContentType("application/json");
        return request;
    }

    private void assertRefused(MockHttpServletRequest request, int status) throws Exception {
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(request, response, chain);

        assertEquals(status, response.getStatus());
        assertNull(chain.getRequest(), "nothing behind this filter may see the body");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/payments/webhook", "/api/quiqup/webhook", "/api/payments/confirm-redirect"})
    void aDeclaredOversizeBodyIsRefusedWithoutBeingRead(String path) throws Exception {
        MockHttpServletRequest request = post(path, new byte[0], "application/json");
        request.addHeader("Content-Length", "99999999");
        MockHttpServletRequest declaresALot = new MockHttpServletRequest("POST", path) {
            @Override public long getContentLengthLong() { return 99_999_999L; }
            @Override public jakarta.servlet.ServletInputStream getInputStream() {
                throw new AssertionError("a body declared over the cap must not be read");
            }
        };

        assertRefused(declaresALot, 413);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/payments/webhook", "/api/quiqup/webhook", "/api/payments/confirm-redirect"})
    void anUndeclaredOversizeBodyIsRefusedOnceTheCapIsPassed(String path) throws Exception {
        assertRefused(chunked(path, new byte[CAP + 1]), 413);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "application/x-www-form-urlencoded",
            "application/x-www-form-urlencoded; charset=UTF-8",
            "APPLICATION/X-WWW-FORM-URLENCODED",
            "multipart/form-data; boundary=x",
            "Multipart/Mixed; boundary=x"})
    void aBodyTheContainerWouldParseForUsIsRefused(String contentType) throws Exception {
        // Both webhooks send JSON, and neither form ever worked here: a form body arrived empty.
        assertRefused(post("/api/payments/webhook", "hmac=abc".getBytes(StandardCharsets.UTF_8), contentType), 415);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/payments/webhook", "/api/quiqup/webhook", "/api/payments/confirm-redirect"})
    void aBodyAtTheCapIsPassedOnIntact(String path) throws Exception {
        byte[] body = new byte[CAP];
        body[CAP - 1] = 'x';
        AtomicReference<byte[]> seen = new AtomicReference<>();
        FilterChain chain = (ServletRequest req, jakarta.servlet.ServletResponse res) ->
                seen.set(((HttpServletRequest) req).getInputStream().readAllBytes());

        filter.doFilter(chunked(path, body), response, chain);

        assertEquals(200, response.getStatus());
        assertArrayEquals(body, seen.get(), "the bytes are what the signature covers, so they must be exact");
    }

    /** The sibling settings read 0 as "no limit", so it is what someone will try in an incident. */
    @ParameterizedTest
    @ValueSource(ints = {0, -1, Integer.MAX_VALUE})
    void aCapThatCouldNotWorkFallsBackToTheDefaultRatherThanRefusingEveryDelivery(int configured) throws Exception {
        WebhookBodyLimitFilter unusable = new WebhookBodyLimitFilter(configured);
        MockFilterChain chain = new MockFilterChain();

        unusable.doFilter(chunked("/api/payments/webhook", new byte[WebhookBodyLimitFilter.DEFAULT_MAX_BODY_BYTES]),
                response, chain);
        assertEquals(200, response.getStatus());
        assertNotNull(chain.getRequest(), "a real delivery must get through");

        MockHttpServletResponse overCap = new MockHttpServletResponse();
        unusable.doFilter(chunked("/api/payments/webhook", new byte[WebhookBodyLimitFilter.DEFAULT_MAX_BODY_BYTES + 1]),
                overCap, new MockFilterChain());
        assertEquals(413, overCap.getStatus(), "and the default still holds");
    }

    @Test
    void theBodyCanStillBeReadAsText() throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        FilterChain chain = (ServletRequest req, jakarta.servlet.ServletResponse res) ->
                seen.set(((HttpServletRequest) req).getReader().readLine());

        filter.doFilter(post("/api/quiqup/webhook", "{\"event\":\"x\"}".getBytes(StandardCharsets.UTF_8),
                "application/json"), response, chain);

        assertEquals("{\"event\":\"x\"}", seen.get());
    }

    @Test
    void nothingElseIsTouched() throws Exception {
        // Uploads are far over this cap and are none of its business.
        MockHttpServletRequest upload = post("/api/product/media", new byte[CAP * 4], "multipart/form-data; boundary=x");
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(upload, response, chain);

        assertSame(upload, chain.getRequest());
        assertEquals(200, response.getStatus());
    }

    @Test
    void itRunsAheadOfSecurityRateLimitingAndTheServletsMultipartHandling() {
        Order order = WebhookBodyLimitFilter.class.getAnnotation(Order.class);

        assertNotNull(order, "an unordered filter runs after everything this one exists to get ahead of");
        assertTrue(order.value() < -9900, "must precede Spring's FormContentFilter, order -9900");
        assertTrue(order.value() > Ordered.HIGHEST_PRECEDENCE, "must follow the request metrics filter");
    }
}
