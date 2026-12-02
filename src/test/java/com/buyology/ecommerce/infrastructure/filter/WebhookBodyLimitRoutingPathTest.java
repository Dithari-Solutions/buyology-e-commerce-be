package com.buyology.ecommerce.infrastructure.filter;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServer;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The body cap has to hold for every spelling of a webhook path, not just the plain one.
 *
 * <p>{@code /api/payments/w%65bhook} reaches the same handler as the plain path, because the container
 * decodes a path before it is routed, but the raw URI matches nothing the filter knows. Encoding one
 * letter walked past the rate limiter's tiers the same way, and here it reaches a controller that
 * trusts this filter to have bounded the read. That decoding belongs to the container, so these
 * requests go over a real socket into a real Tomcat. A mock request would only repeat back whatever
 * the test told it.
 */
class WebhookBodyLimitRoutingPathTest {

    private static final int CAP = 1024;

    private static final List<String> ENCODED_WEBHOOKS = List.of(
            "/api/payments/w%65bhook", "/api/p%61yments/webhook", "/%61pi/payments/webhook",
            "/api/quiqup/w%65bhook", "/api/q%75iqup/webhook", "/%61pi/quiqup/webhook",
            "/api/payments/confirm-r%65direct", "/api/p%61yments/confirm-redirect", "/%61pi/payments/confirm-redirect");

    private final HttpClient client = HttpClient.newHttpClient();
    private final AtomicInteger reachedTheApp = new AtomicInteger();
    private WebServer server;

    /** The same shape as production: this filter in front of one servlet mapped to "/". */
    @BeforeEach
    void startTomcat() {
        server = new TomcatServletWebServerFactory(0).getWebServer(context -> {
            context.addFilter("bodyLimit", new WebhookBodyLimitFilter(CAP))
                    .addMappingForUrlPatterns(null, false, "/*");
            context.addServlet("app", new HttpServlet() {
                @Override
                protected void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
                    reachedTheApp.incrementAndGet();
                    int read = request.getInputStream().readAllBytes().length;
                    response.setStatus(200);
                    response.getOutputStream().write(String.valueOf(read).getBytes(StandardCharsets.UTF_8));
                }
            }).addMapping("/");
        });
        server.start();
    }

    @AfterEach
    void stopTomcat() {
        server.stop();
    }

    private HttpResponse<String> post(String rawPath, int bytes, String contentType) throws Exception {
        HttpRequest request = HttpRequest
                .newBuilder(URI.create("http://localhost:" + server.getPort() + rawPath))
                .header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[bytes]))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void anOversizeBodyIsRefusedOnEveryEncodedSpelling() throws Exception {
        for (String path : ENCODED_WEBHOOKS) {
            assertEquals(413, post(path, CAP + 1, "application/json").statusCode(), path);
        }
        assertEquals(0, reachedTheApp.get(), "nothing behind this filter may see the body");
    }

    /** The other way past it: Tomcat parses a form body for the first request parameter, up to 250 MB. */
    @Test
    void aFormBodyIsRefusedOnEveryEncodedSpelling() throws Exception {
        for (String path : ENCODED_WEBHOOKS) {
            assertEquals(415, post(path, 1, "application/x-www-form-urlencoded").statusCode(), path);
        }
        assertEquals(0, reachedTheApp.get(), "nothing behind this filter may see the body");
    }

    @Test
    void aBodyWithinTheCapIsHandedOnWhole() throws Exception {
        for (String path : ENCODED_WEBHOOKS) {
            HttpResponse<String> response = post(path, CAP, "application/json");

            assertEquals(200, response.statusCode(), path);
            assertEquals(String.valueOf(CAP), response.body(), path);
        }
    }

    /** The cap is for the two webhooks. An upload elsewhere is bigger than this, and must stay untouched. */
    @Test
    void otherPathsAreLeftAlone() throws Exception {
        HttpResponse<String> response = post("/api/p%61yments/initiate", CAP * 4, "application/json");

        assertEquals(200, response.statusCode());
        assertEquals(String.valueOf(CAP * 4), response.body());
    }
}
