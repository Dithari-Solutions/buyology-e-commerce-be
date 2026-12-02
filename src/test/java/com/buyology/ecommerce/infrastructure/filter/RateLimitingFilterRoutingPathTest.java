package com.buyology.ecommerce.infrastructure.filter;

import com.buyology.ecommerce.infrastructure.filter.RateLimitingFilter.RateLimitTier;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServer;
import org.springframework.mock.web.MockHttpServletRequest;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The tier has to come from the path Spring routes on, not the raw URI, and the service key has to stop
 * at the product admin paths.
 *
 * <p>{@code /%61uth/signin} reaches the sign-in handler, because the container decodes the path before
 * routing it, but the raw URI starts with neither {@code /auth/} nor anything else this filter knows, so
 * a credential call dropped from 5 a minute into the PUBLIC tier just by encoding one letter. That
 * decoding belongs to the container, so these requests go over a real socket into a real Tomcat. A mock
 * request would only repeat back whatever the test told it. Redis is absent, so the tiers that must not
 * fail open fall back to their local buckets, which is what the throttling assertions see.
 */
class RateLimitingFilterRoutingPathTest {

    private static final String SERVICE_KEY = "test-service-key";

    /** Each path spelled with one letter of each part of it percent-encoded, then the tier it belongs to. */
    private static final Map<String, RateLimitTier> ENCODED_PATHS = Map.ofEntries(
            Map.entry("/%61uth/signin", RateLimitTier.AUTH_SENSITIVE),
            Map.entry("/auth/s%69gnin", RateLimitTier.AUTH_SENSITIVE),
            Map.entry("/auth/s%69gnup", RateLimitTier.AUTH_SENSITIVE),
            Map.entry("/auth/v%65rify-otp", RateLimitTier.AUTH_SENSITIVE),
            Map.entry("/auth/%66orgot-password", RateLimitTier.AUTH_SENSITIVE),
            Map.entry("/auth/r%65set-password", RateLimitTier.AUTH_SENSITIVE),
            Map.entry("/auth/%61dmin/signin", RateLimitTier.AUTH_SENSITIVE),
            Map.entry("/%61pi/supplier/auth/signin", RateLimitTier.AUTH_SENSITIVE),
            Map.entry("/api/supplier/%61uth/signin", RateLimitTier.AUTH_SENSITIVE),
            Map.entry("/api/supplier/%61pply/step-1", RateLimitTier.AUTH_SENSITIVE),
            Map.entry("/api/supplier/apply/res%65nd-otp", RateLimitTier.AUTH_SENSITIVE),
            Map.entry("/api/v%65rify/email/start", RateLimitTier.AUTH_SENSITIVE),
            Map.entry("/api/v%65rify/phone/start", RateLimitTier.AUTH_SENSITIVE),
            Map.entry("/api/membership/%61uth/set-password", RateLimitTier.AUTH_SENSITIVE),
            Map.entry("/api/users/me/profile/phone/s%65nd-otp", RateLimitTier.AUTH_SENSITIVE),
            Map.entry("/auth/r%65fresh", RateLimitTier.AUTH_REFRESH),
            Map.entry("/auth/refresh/l%6Fgout", RateLimitTier.AUTH_REFRESH),
            Map.entry("/auth/g%6Fogle/callback", RateLimitTier.AUTH_GENERAL),
            Map.entry("/auth/m%66a/verify", RateLimitTier.AUTH_GENERAL),
            Map.entry("/api/p%61rtnership/requests", RateLimitTier.PARTNERSHIP_FORM),
            Map.entry("/api/%61ssistant/chat", RateLimitTier.ASSISTANT),
            Map.entry("/api/%61dmin/users", RateLimitTier.ADMIN),
            Map.entry("/api/p%61yments/webhook", RateLimitTier.PAYMENT_CALLBACK),
            Map.entry("/api/%61nalytics/visit", RateLimitTier.ANALYTICS_BEACON),
            Map.entry("/api/w%61rranty/ABC", RateLimitTier.WARRANTY_LOOKUP));

    private final List<RateLimitTier> tiers = Collections.synchronizedList(new ArrayList<>());
    private final HttpClient client = HttpClient.newHttpClient();
    private WebServer server;

    private final RateLimitingFilter filter =
            new RateLimitingFilter(null, new ObjectMapper(), false, SERVICE_KEY, 0, 0, 0) {
                @Override
                RateLimitTier determineTier(String path) {
                    RateLimitTier tier = super.determineTier(path);
                    tiers.add(tier);
                    return tier;
                }
            };

    /** The same shape as production: this filter in front of one servlet mapped to "/". */
    @BeforeEach
    void startTomcat() {
        server = new TomcatServletWebServerFactory(0).getWebServer(context -> {
            context.addFilter("rateLimiter", filter).addMappingForUrlPatterns(null, false, "/*");
            context.addServlet("app", new HttpServlet() {
                @Override
                protected void service(HttpServletRequest request, HttpServletResponse response) {
                    response.setStatus(200);
                }
            }).addMapping("/");
        });
        server.start();
    }

    @AfterEach
    void stopTomcat() {
        server.stop();
    }

    private int post(String rawPath, String serviceKey) throws Exception {
        HttpRequest.Builder request = HttpRequest
                .newBuilder(URI.create("http://localhost:" + server.getPort() + rawPath))
                .POST(HttpRequest.BodyPublishers.noBody());
        if (serviceKey != null) {
            request.header("X-Service-Key", serviceKey);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    @Test
    void anEncodedPathIsPutInTheTierOfThePathItDecodesTo() throws Exception {
        for (var entry : ENCODED_PATHS.entrySet()) {
            tiers.clear();
            post(entry.getKey(), null);
            assertEquals(List.of(entry.getValue()), tiers, entry.getKey());
        }
    }

    /**
     * Whether a burst far above the tier's limit gets throttled. Not "exactly the Nth call": buckets
     * refill as time passes, and a loaded machine must not turn that into a flaky failure.
     */
    private boolean throttled(String rawPath, String serviceKey) throws Exception {
        for (int i = 0; i < 40; i++) {
            if (post(rawPath, serviceKey) == 429) {
                return true;
            }
        }
        return false;
    }

    @Test
    void theCredentialLimitBitesOnAnEncodedSignIn() throws Exception {
        assertTrue(throttled("/%61uth/signin", null));
    }

    @Test
    void anEncodedSpellingSharesTheBucketOfThePlainOne() throws Exception {
        boolean refused = false;
        for (int i = 0; i < 40 && !refused; i++) {
            refused = post(i % 2 == 0 ? "/auth/signin" : "/auth/s%69gnin", null) == 429;
        }
        assertTrue(refused);
    }

    @Test
    void aPathOnlyLookingExcludedIsNotLetThrough() throws Exception {
        // Starts like a static asset but routes to sign-in. Spring Security's firewall refuses this
        // spelling in production; the limiter should not depend on that.
        post("/css/%2e%2e/auth/signin", null);

        assertEquals(List.of(RateLimitTier.AUTH_SENSITIVE), tiers);
    }

    @Test
    void theServiceKeyDoesNotLiftTheCredentialLimit() throws Exception {
        assertTrue(throttled("/auth/signin", SERVICE_KEY));
    }

    @Test
    void theServiceKeyDoesNotLiftTheOtpLimit() throws Exception {
        assertTrue(throttled("/auth/verify-otp", SERVICE_KEY));
    }

    @Test
    void theServiceKeyDoesNotLiftTheAssistantLimit() throws Exception {
        assertTrue(throttled("/api/assistant/chat", SERVICE_KEY));
    }

    private boolean bypasses(String path, String serviceKey) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        if (serviceKey != null) {
            request.addHeader("X-Service-Key", serviceKey);
        }
        return filter.bypassesThrottle(request, path);
    }

    @Test
    void theServiceKeyStillCoversWhatN8nDoes() {
        for (String path : List.of(
                "/api/admin/product/create", "/api/admin/product", "/api/admin/product/page",
                "/api/admin/product/5b8e5f3e-0000-0000-0000-000000000000/status",
                "/api/admin/product-imports", "/api/admin/product-imports/job/import",
                "/api/admin/specs", "/api/admin/specs/group/options",
                "/api/admin/spec-codes", "/api/admin/brand")) {
            assertTrue(bypasses(path, SERVICE_KEY), path);
        }
    }

    @Test
    void theServiceKeyCoversNothingElse() {
        for (String path : List.of(
                "/auth/signin", "/auth/admin/signin", "/auth/verify-otp", "/auth/reset-password",
                "/auth/refresh", "/auth/google/callback", "/api/assistant/chat", "/api/verify/phone/start",
                "/api/admin/users", "/api/admin/orders", "/api/admin/productivity", "/api/admin/specsheet",
                "/api/product/page", "/api/category", "/api/payments/refunds")) {
            assertFalse(bypasses(path, SERVICE_KEY), path);
        }
    }

    @Test
    void aProductPathWithoutTheRightKeyIsThrottledLikeAnyOther() {
        assertFalse(bypasses("/api/admin/product/create", null));
        assertFalse(bypasses("/api/admin/product/create", "wrong-key"));
    }

    @Test
    void anUnsetKeyBypassesNothing() {
        RateLimitingFilter noKey = new RateLimitingFilter(null, new ObjectMapper(), false, "", 0, 0, 0);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/admin/product/create");
        request.addHeader("X-Service-Key", "");

        assertFalse(noKey.bypassesThrottle(request, "/api/admin/product/create"));
    }
}
