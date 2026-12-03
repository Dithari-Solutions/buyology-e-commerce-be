package com.buyology.ecommerce.infrastructure.filter;

import com.buyology.ecommerce.infrastructure.catalogue.CatalogueCacheSettings;
import com.buyology.ecommerce.infrastructure.catalogue.CatalogueHotKeys;
import com.buyology.ecommerce.infrastructure.catalogue.CatalogueRefreshAuth;
import com.buyology.ecommerce.infrastructure.catalogue.CatalogueRefresher;
import com.buyology.ecommerce.infrastructure.catalogue.FakeVersions;
import com.buyology.ecommerce.infrastructure.catalogue.MutableClock;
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
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A background reload over a real socket: the refresher's loopback request, the secret header, the
 * socket-level loopback check and the cache filter answering it, in a real Tomcat.
 */
class CatalogueLoopbackReloadTest {

    private static final String KEY = "/api/product/search?q=phone";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-04T10:00:00Z"));
    private final FakeVersions versions = new FakeVersions(100);
    private final CatalogueRefreshAuth auth = new CatalogueRefreshAuth();
    private final AtomicInteger served = new AtomicInteger();
    private final HttpClient client = HttpClient.newHttpClient();
    private final CatalogueHotKeys noRanking = new CatalogueHotKeys() {
        @Override public void add(Map<String, Long> hits, long nowMillis) { }
        @Override public List<String> top(int limit, long nowMillis) { return List.of(); }
        @Override public void heartbeat(String instanceId, long nowMillis) { }
        @Override public boolean otherReplicaServing(String instanceId, long sinceMillis) { return false; }
        @Override public void leave(String instanceId) { }
    };
    private final CatalogueRefresher refresher = new CatalogueRefresher(CatalogueCacheSettings.defaults(), auth, noRanking,
            clock, CatalogueRefresher.loopback(), () -> { });
    private final CatalogueCacheFilter filter =
            new CatalogueCacheFilter(CatalogueCacheSettings.defaults(), versions, refresher, clock);
    private WebServer server;

    @BeforeEach
    void startTomcat() {
        server = new TomcatServletWebServerFactory(0).getWebServer(context -> {
            context.addFilter("catalogueCache", filter).addMappingForUrlPatterns(null, false, "/*");
            context.addServlet("app", new HttpServlet() {
                @Override
                protected void service(HttpServletRequest request, HttpServletResponse response) throws IOException {
                    response.setContentType("application/json");
                    response.getWriter().write("{\"data\":" + served.incrementAndGet() + "}");
                }
            }).addMapping("/");
        });
        server.start();
        refresher.onWebServerReady(server.getPort());
    }

    @AfterEach
    void stop() {
        refresher.destroy();
        server.stop();
    }

    private HttpResponse<String> visit() throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getPort() + KEY)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void aStaleServeIsFollowedByARealReloadThroughThisProcessesOwnPort() throws Exception {
        assertEquals("{\"data\":1}", visit().body());
        clock.advance(Duration.ofMinutes(11));

        HttpResponse<String> stale = visit();
        assertEquals("STALE", stale.headers().firstValue("X-Catalogue-Cache").orElse(null));
        assertEquals("{\"data\":1}", stale.body());

        long giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (filter.needsReload(KEY)) {
            assertTrue(System.nanoTime() < giveUp, "the background reload never landed");
            Thread.sleep(10);
        }
        HttpResponse<String> after = visit();
        assertEquals("HIT", after.headers().firstValue("X-Catalogue-Cache").orElse(null));
        assertEquals("{\"data\":2}", after.body());
        assertEquals(2, served.get(), "one load for the visitor, one in the background");
    }

    @Test
    void theSecretHeaderFromOutsideTheProcessIsAnOrdinaryVisit() throws Exception {
        visit();
        HttpResponse<String> forged = client.send(HttpRequest
                .newBuilder(URI.create("http://127.0.0.1:" + server.getPort() + KEY))
                .header(CatalogueRefreshAuth.HEADER, "not-the-secret").build(), HttpResponse.BodyHandlers.ofString());
        assertEquals("HIT", forged.headers().firstValue("X-Catalogue-Cache").orElse(null),
                "served from the cache like anyone else, never a forced load");
        assertEquals(1, served.get());
    }
}
