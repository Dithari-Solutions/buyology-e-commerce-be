package com.buyology.ecommerce.infrastructure.filter;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class CatalogueCacheConcurrencyTest {
    private static final long WAIT_MS = 200;
    private static final String CACHE_HEADER = "X-Catalogue-Cache";
    private final CatalogueCacheFilter waitBounded = new CatalogueCacheFilter(WAIT_MS);
    private final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    private final ExecutorService executor = Executors.newCachedThreadPool();

    /** A load that goes nowhere until the test lets go, as a read that never returns would. */
    private final FilterChain stuckChain = (request, response) -> {
        entered.countDown();
        try { assertTrue(release.await(10, TimeUnit.SECONDS)); } catch (InterruptedException e) { throw new RuntimeException(e); }
        response.setContentType("application/json"); response.getWriter().write("{\"data\":\"stuck\"}");
    };
    private static FilterChain servingJson(String body) {
        return (request, response) -> { response.setContentType("application/json"); response.getWriter().write(body); };
    }
    private static MockHttpServletRequest get(String query) {
        var request = new MockHttpServletRequest("GET", "/api/product/search");
        request.setRequestURI("/api/product/search");
        request.setQueryString(query);
        return request;
    }
    private MockHttpServletResponse send(String query, FilterChain chain) throws Exception {
        var response = new MockHttpServletResponse();
        waitBounded.doFilter(get(query), response, chain);
        return response;
    }
    private Future<MockHttpServletResponse> startStuckLoad(String query) throws Exception {
        Future<MockHttpServletResponse> load = executor.submit(() -> send(query, stuckChain));
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        return load;
    }
    /** A different cache key that lands on the same lock stripe, so it shares a load only by accident. */
    private static String sameStripeAs(String query) {
        int stripe = Math.floorMod(("/api/product/search?" + query).hashCode(), 64);
        for (int i = 0; ; i++) {
            String other = "page=" + i;
            if (Math.floorMod(("/api/product/search?" + other).hashCode(), 64) == stripe) return other;
        }
    }
    @AfterEach void finish() { release.countDown(); executor.shutdownNow(); }

    @Test void aStuckLoadHoldsAnotherRequestOnlyUntilTheWaitRunsOut() throws Exception {
        Future<MockHttpServletResponse> stuck = startStuckLoad("q=phone");
        long began = System.nanoTime();
        MockHttpServletResponse second = send("q=phone", servingJson("{\"data\":\"own\"}"));
        long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began);
        assertFalse(stuck.isDone(), "the load must still be stuck, or nothing was proved");
        assertEquals("BYPASS", second.getHeader(CACHE_HEADER));
        assertEquals("{\"data\":\"own\"}", second.getContentAsString());
        assertTrue(waited >= WAIT_MS - 10 && waited < 2_000, "waited " + waited + "ms");
    }
    /** Loads are single-flight per key now, not per lock stripe: a stuck key holds no other key at all. */
    @Test void aStuckLoadNeverHoldsAnUnrelatedKeyEvenOnWhatWasItsStripe() throws Exception {
        Future<MockHttpServletResponse> stuck = startStuckLoad("q=phone");
        long began = System.nanoTime();
        MockHttpServletResponse neighbour = send(sameStripeAs("q=phone"), servingJson("{\"data\":[]}"));
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began) < WAIT_MS, "it must not wait at all");
        assertFalse(stuck.isDone());
        assertNull(neighbour.getHeader(CACHE_HEADER), "its own load, not a BYPASS");
        assertEquals("{\"data\":[]}", neighbour.getContentAsString());
        assertEquals("HIT", send(sameStripeAs("q=phone"), servingJson("{\"data\":\"not-this\"}")).getHeader(CACHE_HEADER),
                "and it was stored");
    }
    @Test void aHitNeverQueuesBehindALoadOnItsStripe() throws Exception {
        String neighbour = sameStripeAs("q=phone");
        send(neighbour, servingJson("{\"data\":\"cached\"}"));
        startStuckLoad("q=phone");
        MockHttpServletResponse hit = send(neighbour, servingJson("{\"data\":\"not-this\"}"));
        assertEquals("HIT", hit.getHeader(CACHE_HEADER), "behind the lock, this would time out into a BYPASS");
        assertEquals("{\"data\":\"cached\"}", hit.getContentAsString());
    }
    @Test void aBypassedResponseIsNeitherStoredNorMarkedCacheable() throws Exception {
        // A public Cache-Control here would license a browser to keep a body whose sale boundary was
        // never read. Without one, Spring Security's no-store stands.
        startStuckLoad("q=phone");
        MockHttpServletResponse bypassed = send("q=phone", servingJson("{\"data\":\"own\"}"));
        assertNull(bypassed.getHeader("Cache-Control"));
        release.countDown();
        assertNotEquals("{\"data\":\"own\"}", send("q=phone", servingJson("{\"data\":\"next\"}")).getContentAsString());
    }
    @Test void aLoadThatFinallyFinishesStillFillsTheCache() throws Exception {
        Future<MockHttpServletResponse> stuck = startStuckLoad("q=phone");
        send("q=phone", servingJson("{\"data\":\"own\"}"));
        release.countDown();
        stuck.get(5, TimeUnit.SECONDS);
        MockHttpServletResponse next = send("q=phone", servingJson("{\"data\":\"not-this\"}"));
        assertEquals("HIT", next.getHeader(CACHE_HEADER));
        assertEquals("{\"data\":\"stuck\"}", next.getContentAsString());
    }
    @Test void aFailedLoadReleasesItsStripe() throws Exception {
        FilterChain failing = (request, response) -> { throw new jakarta.servlet.ServletException("database down"); };
        assertThrows(jakarta.servlet.ServletException.class, () -> send("q=phone", failing));
        assertNull(send("q=phone", servingJson("{\"data\":[]}")).getHeader(CACHE_HEADER), "BYPASS would mean the lock was kept");
    }
    @Test void anInterruptedWaiterRunsUncachedAndKeepsItsInterrupt() throws Exception {
        startStuckLoad("q=phone");
        Thread.currentThread().interrupt();
        try {
            assertEquals("BYPASS", send("q=phone", servingJson("{\"data\":\"own\"}")).getHeader(CACHE_HEADER));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }

    @Test void concurrentRequestsComputeOnePublicResponse() throws Exception {
        CatalogueCacheFilter filter = new CatalogueCacheFilter();
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        FilterChain chain = (request, response) -> {
            calls.incrementAndGet(); entered.countDown();
            try { assertTrue(release.await(5, TimeUnit.SECONDS)); } catch (InterruptedException e) { throw new RuntimeException(e); }
            response.setContentType("application/json"); response.getWriter().write("{\"data\":[]}");
        };
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Callable<MockHttpServletResponse> load = () -> {
                var request = new MockHttpServletRequest("GET", "/api/product");
                request.setQueryString("lang=EN&countryCode=UAE");
                var response = new MockHttpServletResponse();
                filter.doFilter(request, response, chain); return response;
            };
            Future<MockHttpServletResponse> first = executor.submit(load);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            Future<MockHttpServletResponse> second = executor.submit(load);
            release.countDown();
            assertEquals(first.get(5, TimeUnit.SECONDS).getContentAsString(), second.get(5, TimeUnit.SECONDS).getContentAsString());
            assertEquals(1, calls.get());
        } finally { executor.shutdownNow(); }
    }
}
