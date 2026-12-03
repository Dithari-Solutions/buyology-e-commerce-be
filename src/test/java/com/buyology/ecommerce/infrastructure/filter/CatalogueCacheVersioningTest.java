package com.buyology.ecommerce.infrastructure.filter;

import com.buyology.ecommerce.infrastructure.catalogue.CatalogueCacheSettings;
import com.buyology.ecommerce.infrastructure.catalogue.CatalogueCacheView;
import com.buyology.ecommerce.infrastructure.catalogue.CatalogueRefreshHooks;
import com.buyology.ecommerce.infrastructure.catalogue.FakeVersions;
import com.buyology.ecommerce.infrastructure.catalogue.MutableClock;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The cache with a catalogue version behind it: entries live until the catalogue changes, are served
 * stale only where that is safe, never past a price change, and fall back to the old flat TTL when the
 * version cannot be trusted.
 */
class CatalogueCacheVersioningTest {

    private static final String PATH = "/api/product/search";
    private static final String HEADER = "X-Catalogue-Cache";
    private static final String INTERNAL = "X-Test-Internal";
    private static final Instant START = Instant.parse("2026-12-04T10:00:00Z");

    /** Records what the cache asks of the refresher; a request carrying {@link #INTERNAL} is a reload. */
    static final class RecordingHooks implements CatalogueRefreshHooks {
        final List<String> reloads = new CopyOnWriteArrayList<>();
        final Map<String, Long> boundaries = new ConcurrentHashMap<>();
        final List<String> hits = new CopyOnWriteArrayList<>();
        volatile CatalogueCacheView cache;

        @Override public boolean isInternalRefresh(HttpServletRequest request) { return request.getHeader(INTERNAL) != null; }
        @Override public void reloadInBackground(String key) { reloads.add(key); }
        @Override public void reloadAt(String key, long atMillis) { boundaries.put(key, atMillis); }
        @Override public void recordHit(String key) { hits.add(key); }
        @Override public void attach(CatalogueCacheView cache) { this.cache = cache; }
    }

    private final MutableClock clock = new MutableClock(START);
    private final FakeVersions versions = new FakeVersions(100);
    private final RecordingHooks hooks = new RecordingHooks();
    private CatalogueCacheFilter filter = filter(CatalogueCacheSettings.defaults());
    private final AtomicInteger loads = new AtomicInteger();
    private final ExecutorService executor = Executors.newCachedThreadPool();

    @AfterEach
    void stop() {
        executor.shutdownNow();
    }

    private CatalogueCacheFilter filter(CatalogueCacheSettings settings) {
        return new CatalogueCacheFilter(settings, versions, hooks, clock);
    }

    private FilterChain serving(String body) {
        return (request, response) -> {
            loads.incrementAndGet();
            response.setContentType("application/json");
            response.getWriter().write(body);
        };
    }

    private static MockHttpServletRequest request(String query) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", PATH);
        request.setRequestURI(PATH);
        request.setQueryString(query);
        return request;
    }

    private MockHttpServletResponse get(String query, FilterChain chain) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request(query), response, chain);
        return response;
    }

    private MockHttpServletResponse internalReload(String query, FilterChain chain) throws Exception {
        MockHttpServletRequest request = request(query);
        request.addHeader(INTERNAL, "yes");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, chain);
        return response;
    }

    private static String sale(Instant boundary) {
        return "{\"data\":[{\"sku\":\"MBP\",\"storePrice\":750.00,\"flashSaleEndsAt\":\"" + boundary + "\"}]}";
    }

    // ── Long-lived while nothing changes ─────────────────────────────────────

    @Test
    void anEntryOutlivesTheOldMinuteWhileTheCatalogueIsUnchanged() throws Exception {
        get("q=phone", serving("{\"data\":\"A\"}"));
        clock.advance(Duration.ofMinutes(9));

        MockHttpServletResponse hit = get("q=phone", serving("{\"data\":\"B\"}"));

        assertEquals("HIT", hit.getHeader(HEADER));
        assertEquals("{\"data\":\"A\"}", hit.getContentAsString());
        assertEquals(1, loads.get(), "nine minutes on, the old 60s cache would have reloaded nine times");
        assertEquals("public, max-age=60, stale-while-revalidate=300", hit.getHeader("Cache-Control"),
                "a browser's licence is unchanged by the server keeping its copy longer");
        assertNull(hit.getHeader("Age"), "an Age past max-age would make browsers treat a current page as stale");
    }

    @Test
    void aChangeToTheCatalogueReloadsOnTheNextRequest() throws Exception {
        get("q=phone", serving("{\"data\":\"A\"}"));
        versions.bump();

        MockHttpServletResponse next = get("q=phone", serving("{\"data\":\"B\"}"));

        assertEquals("{\"data\":\"B\"}", next.getContentAsString(), "a client that refetches after a change must see it");
        assertEquals(2, loads.get());
        assertEquals("HIT", get("q=phone", serving("{\"data\":\"C\"}")).getHeader(HEADER));
    }

    @Test
    void aChangeMadeWhileALoadRunsMarksThatLoadAsAlreadyOld() throws Exception {
        FilterChain changesMidway = (request, response) -> {
            loads.incrementAndGet();
            versions.bump(); // committed while this load was reading
            response.setContentType("application/json");
            response.getWriter().write("{\"data\":\"A\"}");
        };
        get("q=phone", changesMidway);

        MockHttpServletResponse next = get("q=phone", serving("{\"data\":\"B\"}"));

        assertEquals("{\"data\":\"B\"}", next.getContentAsString(),
                "the version is read when the load starts, so a body that may predate the change is not trusted");
    }

    @Test
    void thisReplicasOwnChangeWithRedisDownStillInvalidates() throws Exception {
        get("q=phone", serving("{\"data\":\"A\"}"));
        versions.bumpLocally();

        assertEquals("{\"data\":\"B\"}", get("q=phone", serving("{\"data\":\"B\"}")).getContentAsString());
    }

    // ── Stale-while-revalidate ───────────────────────────────────────────────

    @Test
    void pastTheSoftTtlTheCopyIsServedOnceAndReloadedBehindTheVisitor() throws Exception {
        get("q=phone", serving("{\"data\":\"A\"}"));
        clock.advance(Duration.ofMinutes(11));

        MockHttpServletResponse stale = get("q=phone", serving("{\"data\":\"B\"}"));

        assertEquals("STALE", stale.getHeader(HEADER));
        assertEquals("{\"data\":\"A\"}", stale.getContentAsString(), "the visitor does not wait for the database");
        assertEquals("no-cache", stale.getHeader("Cache-Control"), "and no browser keeps the stale copy");
        assertEquals(1, loads.get());
        assertEquals(List.of(PATH + "?q=phone"), hooks.reloads);
        assertTrue(hooks.cache.needsReload(PATH + "?q=phone"));

        // The refresher's reload arrives as a request of its own.
        MockHttpServletResponse reload = internalReload("q=phone", serving("{\"data\":\"B\"}"));
        assertEquals("REFRESH", reload.getHeader(HEADER));
        assertFalse(hooks.cache.needsReload(PATH + "?q=phone"));

        MockHttpServletResponse after = get("q=phone", serving("{\"data\":\"C\"}"));
        assertEquals("HIT", after.getHeader(HEADER));
        assertEquals("{\"data\":\"B\"}", after.getContentAsString());
        assertEquals(2, loads.get());
    }

    @Test
    void aReloadOfAFreshPageDoesNoWork() throws Exception {
        get("q=phone", serving("{\"data\":\"A\"}"));
        MockHttpServletResponse reload = internalReload("q=phone", serving("{\"data\":\"B\"}"));
        assertEquals(204, reload.getStatus());
        assertEquals("FRESH", reload.getHeader(HEADER));
        assertEquals(1, loads.get());
    }

    @Test
    void aChangedPageWaitsForTheReloadAlreadyRunningRatherThanShowTheOldOne() throws Exception {
        get("q=phone", serving("{\"data\":\"A\"}"));
        versions.bump();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        Future<MockHttpServletResponse> loader = executor.submit(() -> get("q=phone", blockingUntil(entered, release, "B")));
        assertTrue(entered.await(5, TimeUnit.SECONDS));

        Future<MockHttpServletResponse> waiter = executor.submit(() -> get("q=phone", serving("{\"data\":\"not-this\"}")));
        Thread.sleep(100);
        assertFalse(waiter.isDone(), "it waits for the reload, up to changeWait");
        release.countDown();

        MockHttpServletResponse waited = waiter.get(5, TimeUnit.SECONDS);
        assertEquals("HIT", waited.getHeader(HEADER));
        assertEquals("{\"data\":\"B\"}", waited.getContentAsString());
        assertEquals("{\"data\":\"B\"}", loader.get(5, TimeUnit.SECONDS).getContentAsString());
        assertEquals(2, loads.get(), "one reload for both");
    }

    @Test
    void aChangedPageIsServedStaleOnlyWhenTheRunningReloadIsSlow() throws Exception {
        filter = filter(CatalogueCacheSettings.defaults().withChangeWait(Duration.ofMillis(100)));
        get("q=phone", serving("{\"data\":\"A\"}"));
        versions.bump();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        executor.submit(() -> get("q=phone", blockingUntil(entered, release, "B")));
        assertTrue(entered.await(5, TimeUnit.SECONDS));

        long began = System.nanoTime();
        MockHttpServletResponse stale = get("q=phone", serving("{\"data\":\"not-this\"}"));
        long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began);

        assertEquals("STALE", stale.getHeader(HEADER));
        assertEquals("{\"data\":\"A\"}", stale.getContentAsString());
        assertTrue(waited >= 90 && waited < 2_000, "waited " + waited + "ms");
        release.countDown();
    }

    @Test
    void manyRequestsForAChangedPageCostOneLoad() throws Exception {
        get("q=phone", serving("{\"data\":\"A\"}"));
        versions.bump();
        CountDownLatch go = new CountDownLatch(1);
        FilterChain slow = (request, response) -> {
            loads.incrementAndGet();
            try { Thread.sleep(200); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            response.setContentType("application/json");
            response.getWriter().write("{\"data\":\"B\"}");
        };
        List<Future<MockHttpServletResponse>> all = new CopyOnWriteArrayList<>();
        for (int i = 0; i < 8; i++) {
            all.add(executor.submit(() -> {
                go.await();
                return get("q=phone", slow);
            }));
        }
        go.countDown();
        for (Future<MockHttpServletResponse> one : all) {
            assertEquals("{\"data\":\"B\"}", one.get(5, TimeUnit.SECONDS).getContentAsString());
        }
        assertEquals(2, loads.get(), "the first load and exactly one reload");
    }

    @Test
    void aReloadRequestedWhileOneRunsIsNotRepeated() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        executor.submit(() -> get("q=phone", blockingUntil(entered, release, "A")));
        assertTrue(entered.await(5, TimeUnit.SECONDS));

        MockHttpServletResponse reload = internalReload("q=phone", serving("{\"data\":\"B\"}"));

        assertEquals(204, reload.getStatus());
        assertEquals("COALESCED", reload.getHeader(HEADER));
        assertEquals(1, loads.get());
        release.countDown();
    }

    // ── The hard cap ─────────────────────────────────────────────────────────

    @Test
    void nothingOlderThanTheHardTtlIsServedEvenWithTheVersionUnchanged() throws Exception {
        get("q=phone", serving("{\"data\":\"A\"}"));
        clock.advance(Duration.ofMinutes(31));

        MockHttpServletResponse next = get("q=phone", serving("{\"data\":\"B\"}"));

        assertEquals("{\"data\":\"B\"}", next.getContentAsString());
        assertNull(next.getHeader(HEADER), "a plain load, not a stale serve");
    }

    // ── Price boundaries ─────────────────────────────────────────────────────

    @Test
    void aStaleCopyIsNeverServedPastItsPriceChange() throws Exception {
        Instant saleEnds = START.plus(Duration.ofMinutes(12));
        get("q=phone", serving(sale(saleEnds)));
        assertEquals(saleEnds.toEpochMilli(), hooks.boundaries.get(PATH + "?q=phone"),
                "the refresher is asked to reload just after the boundary");

        clock.advance(Duration.ofMinutes(11));
        assertEquals("STALE", get("q=phone", serving("{\"data\":\"after\"}")).getHeader(HEADER),
                "past the soft TTL but before the sale ends, the stale copy is still true");

        clock.set(saleEnds);
        MockHttpServletResponse atBoundary = get("q=phone", serving("{\"data\":\"after\"}"));
        assertEquals("{\"data\":\"after\"}", atBoundary.getContentAsString(),
                "at the boundary the sale price is no longer true and must not be served");
    }

    @Test
    void aChangedPageQuotingAnEndedSaleIsNotOfferedAsAFallback() throws Exception {
        filter = filter(CatalogueCacheSettings.defaults().withChangeWait(Duration.ofMillis(50))
                .withLoadWait(Duration.ofMillis(50)));
        Instant saleEnds = START.plus(Duration.ofMinutes(5));
        get("q=phone", serving(sale(saleEnds)));
        versions.bump();
        clock.set(saleEnds.plusSeconds(1));
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        executor.submit(() -> get("q=phone", blockingUntil(entered, release, "slow")));
        assertTrue(entered.await(5, TimeUnit.SECONDS));

        MockHttpServletResponse next = get("q=phone", serving("{\"data\":\"own\"}"));

        assertEquals("BYPASS", next.getHeader(HEADER));
        assertEquals("{\"data\":\"own\"}", next.getContentAsString(), "never the ended sale price");
        release.countDown();
    }

    @Test
    void aFreshHitOnASalePageKeepsTheBrowserBoundedByTheSale() throws Exception {
        Instant saleEnds = START.plus(Duration.ofMinutes(3));
        get("q=phone", serving(sale(saleEnds)));
        clock.advance(Duration.ofMinutes(2).plusSeconds(30));

        MockHttpServletResponse hit = get("q=phone", serving("{}"));

        assertEquals("HIT", hit.getHeader(HEADER));
        assertEquals("public, max-age=30", hit.getHeader("Cache-Control"));
    }

    // ── Redis down: the old flat TTL ─────────────────────────────────────────

    @Test
    void withTheVersionUntrustedTheCacheIsTheOldSixtySecondOne() throws Exception {
        versions.trusted(false);
        get("q=phone", serving("{\"data\":\"A\"}"));

        clock.advance(Duration.ofSeconds(59));
        MockHttpServletResponse hit = get("q=phone", serving("{\"data\":\"B\"}"));
        assertEquals("HIT", hit.getHeader(HEADER));
        assertEquals("59", hit.getHeader("Age"), "as before: downstream caches do not restart the clock");

        clock.advance(Duration.ofSeconds(2));
        MockHttpServletResponse expired = get("q=phone", serving("{\"data\":\"B\"}"));
        assertEquals("{\"data\":\"B\"}", expired.getContentAsString());
        assertNull(expired.getHeader(HEADER), "no stale serving without a version to trust");
        assertTrue(hooks.reloads.isEmpty());
    }

    @Test
    void losingTrustCutsALongLivedEntryBackToTheFlatTtl() throws Exception {
        get("q=phone", serving("{\"data\":\"A\"}"));
        clock.advance(Duration.ofMinutes(2));
        versions.trusted(false); // another replica may have changed the catalogue unheard

        assertEquals("{\"data\":\"B\"}", get("q=phone", serving("{\"data\":\"B\"}")).getContentAsString());
    }

    @Test
    void aBrokenVersionSourceDegradesInsteadOfFailingTheRequest() throws Exception {
        com.buyology.ecommerce.infrastructure.catalogue.CatalogueVersionView broken =
                new com.buyology.ecommerce.infrastructure.catalogue.CatalogueVersionView() {
                    @Override public Snapshot snapshot() { throw new IllegalStateException("boom"); }
                    @Override public boolean isTrusted() { throw new IllegalStateException("boom"); }
                };
        CatalogueRefreshHooks throwing = new CatalogueRefreshHooks() {
            @Override public boolean isInternalRefresh(HttpServletRequest request) { throw new IllegalStateException("boom"); }
            @Override public void reloadInBackground(String key) { throw new IllegalStateException("boom"); }
            @Override public void reloadAt(String key, long atMillis) { throw new IllegalStateException("boom"); }
            @Override public void recordHit(String key) { throw new IllegalStateException("boom"); }
            @Override public void attach(CatalogueCacheView cache) { }
        };
        filter = new CatalogueCacheFilter(CatalogueCacheSettings.defaults(), broken, throwing, clock);

        String body = sale(START.plusSeconds(600)); // also exercises the boundary hook
        assertEquals(body, get("q=phone", serving(body)).getContentAsString());
        MockHttpServletResponse hit = get("q=phone", serving("{}"));
        assertEquals("HIT", hit.getHeader(HEADER), "the flat-TTL cache still works");
        assertEquals(body, hit.getContentAsString());
    }

    // ── Memory ───────────────────────────────────────────────────────────────

    @Test
    void overBudgetTheLeastRecentlyUsedEntryGoes() throws Exception {
        filter = filter(CatalogueCacheSettings.defaults().withBudget(2, 64L * 1024 * 1024));
        get("q=a", serving("{\"data\":\"a\"}"));
        clock.advance(Duration.ofSeconds(1));
        get("q=b", serving("{\"data\":\"b\"}"));
        clock.advance(Duration.ofSeconds(1));
        assertEquals("HIT", get("q=a", serving("{}")).getHeader(HEADER)); // a is now the more recent
        clock.advance(Duration.ofSeconds(1));
        get("q=c", serving("{\"data\":\"c\"}"));

        assertTrue(hooks.cache.holds(PATH + "?q=a"));
        assertFalse(hooks.cache.holds(PATH + "?q=b"), "b was the least recently used");
        assertTrue(hooks.cache.holds(PATH + "?q=c"));
        assertEquals(List.of(PATH + "?q=c", PATH + "?q=a"), hooks.cache.recentKeys(5));
    }

    @Test
    void unservableEntriesGoBeforeAnyLiveOne() throws Exception {
        filter = filter(CatalogueCacheSettings.defaults().withBudget(2, 64L * 1024 * 1024));
        get("q=sale", serving(sale(START.plusSeconds(30))));
        get("q=b", serving("{\"data\":\"b\"}"));
        clock.advance(Duration.ofSeconds(31));
        get("q=b", serving("{}")); // b recently used, the sale entry now past its boundary
        get("q=c", serving("{\"data\":\"c\"}"));

        assertFalse(hooks.cache.holds(PATH + "?q=sale"));
        assertTrue(hooks.cache.holds(PATH + "?q=b"));
    }

    private FilterChain blockingUntil(CountDownLatch entered, CountDownLatch release, String body) {
        return (request, response) -> {
            loads.incrementAndGet();
            entered.countDown();
            try {
                assertTrue(release.await(10, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            response.setContentType("application/json");
            response.getWriter().write("{\"data\":\"" + body + "\"}");
        };
    }
}
