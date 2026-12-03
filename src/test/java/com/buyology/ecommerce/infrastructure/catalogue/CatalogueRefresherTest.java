package com.buyology.ecommerce.infrastructure.catalogue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Status;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** Background reloads: bounded, never duplicated, aimed at the hottest pages, and the warm-up hold. */
class CatalogueRefresherTest {

    private static final int PORT = 8080;

    /** Records reloads; can be made to hold them until released. */
    static final class FakeTransport implements CatalogueRefresher.Transport {
        final List<String> sent = new CopyOnWriteArrayList<>();
        final List<String> tokens = new CopyOnWriteArrayList<>();
        volatile CountDownLatch gate = new CountDownLatch(0);

        @Override
        public int get(int port, String pathAndQuery, String token, Duration timeout) throws Exception {
            assertEquals(PORT, port);
            sent.add(pathAndQuery);
            tokens.add(token);
            assertTrue(gate.await(10, TimeUnit.SECONDS));
            return 200;
        }
    }

    static final class FakeHotKeys implements CatalogueHotKeys {
        volatile List<String> top = List.of();
        volatile boolean peerServing;
        volatile boolean down;
        final Map<String, Long> added = new ConcurrentHashMap<>();
        final Set<String> heartbeats = ConcurrentHashMap.newKeySet();

        @Override public void add(Map<String, Long> hits, long nowMillis) {
            if (down) throw new IllegalStateException("redis down");
            hits.forEach((k, v) -> added.merge(k, v, Long::sum));
        }
        @Override public List<String> top(int limit, long nowMillis) {
            if (down) throw new IllegalStateException("redis down");
            return top.stream().limit(limit).toList();
        }
        @Override public void heartbeat(String instanceId, long nowMillis) { heartbeats.add(instanceId); }
        @Override public boolean otherReplicaServing(String instanceId, long sinceMillis) {
            if (down) throw new IllegalStateException("redis down");
            return peerServing;
        }
        @Override public void leave(String instanceId) { }
    }

    /** A cache view the test controls. */
    static final class FakeCache implements CatalogueCacheView {
        final Set<String> fresh = ConcurrentHashMap.newKeySet();
        final Set<String> held = ConcurrentHashMap.newKeySet();
        volatile List<String> recent = List.of();
        @Override public boolean needsReload(String key) { return !fresh.contains(key); }
        @Override public boolean holds(String key) { return held.contains(key); }
        @Override public List<String> recentKeys(int limit) { return recent.stream().limit(limit).toList(); }
    }

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-04T10:00:00Z"));
    private final FakeTransport transport = new FakeTransport();
    private final FakeHotKeys hotKeys = new FakeHotKeys();
    private final FakeCache cache = new FakeCache();
    private final CatalogueRefreshAuth auth = new CatalogueRefreshAuth();
    private final AtomicInteger startupBumps = new AtomicInteger();
    private final List<CatalogueRefresher> started = new ArrayList<>();

    private CatalogueRefresher refresher(int threads, int queue, int aheadKeys, int warmupKeys) {
        CatalogueCacheSettings settings = CatalogueCacheSettings.defaults()
                .withRefresh(threads, queue, aheadKeys, Duration.ofMillis(10), warmupKeys, Duration.ofSeconds(45));
        CatalogueRefresher refresher = new CatalogueRefresher(settings, auth, hotKeys, clock, transport,
                startupBumps::incrementAndGet);
        refresher.attach(cache);
        started.add(refresher);
        return refresher;
    }

    @AfterEach
    void stop() {
        transport.gate.countDown();
        started.forEach(CatalogueRefresher::destroy);
    }

    private static void await(BooleanSupplier condition, String what) throws InterruptedException {
        long giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > giveUp) fail("timed out waiting: " + what);
            Thread.sleep(5);
        }
    }

    @Test
    void nothingIsSentBeforeTheWebServerIsUp() {
        CatalogueRefresher refresher = refresher(1, 4, 3, 0);
        refresher.reloadInBackground("/api/product?page=0");
        assertTrue(transport.sent.isEmpty());
    }

    @Test
    void aReloadAlreadyQueuedOrRunningIsNotQueuedAgain() throws Exception {
        CatalogueRefresher refresher = refresher(1, 4, 3, 0);
        refresher.onWebServerReady(PORT);
        transport.gate = new CountDownLatch(1);

        assertTrue(refresher.submit("/api/product?page=0", null));
        assertFalse(refresher.submit("/api/product?page=0", null), "single-flight per key");
        await(() -> transport.sent.size() == 1, "the first reload");
        refresher.reloadInBackground("/api/product?page=0");
        assertEquals(1, refresher.inFlight());

        transport.gate.countDown();
        await(() -> refresher.inFlight() == 0, "the reload to finish");
        assertEquals(List.of("/api/product?page=0"), transport.sent);
        assertEquals(auth.token(), transport.tokens.get(0), "every reload carries this process's secret");
    }

    @Test
    void reloadsBeyondTheQueueAreDroppedNotPiledUp() throws Exception {
        CatalogueRefresher refresher = refresher(1, 2, 3, 0);
        refresher.onWebServerReady(PORT);
        transport.gate = new CountDownLatch(1);
        int accepted = 0;
        for (int i = 0; i < 10; i++) {
            if (refresher.submit("/api/product?page=" + i, null)) accepted++;
        }
        assertEquals(3, accepted, "one running and two queued");
        transport.gate.countDown();
        await(() -> refresher.inFlight() == 0, "the queue to drain");
        assertEquals(3, transport.sent.size());
    }

    @Test
    void afterAChangeTheHottestPagesThatNeedItAreReloaded() throws Exception {
        CatalogueRefresher refresher = refresher(2, 16, 3, 0);
        refresher.onWebServerReady(PORT);
        hotKeys.top = List.of("/api/product?page=0", "/api/category", "/api/brand", "/api/product?page=9");
        cache.fresh.add("/api/category");

        refresher.onVersionChanged();
        refresher.onVersionChanged(); // a burst of changes is one pass

        await(() -> transport.sent.size() == 2, "the refresh-ahead pass");
        Thread.sleep(50);
        assertEquals(Set.of("/api/product?page=0", "/api/brand"), Set.copyOf(transport.sent),
                "the three hottest, less the one already fresh");
    }

    @Test
    void withoutTheSharedRankingThisReplicasOwnRecentPagesStandIn() {
        CatalogueRefresher refresher = refresher(1, 4, 3, 0);
        hotKeys.down = true;
        cache.recent = List.of("/api/product?page=1", "/api/product?page=2");
        assertEquals(List.of("/api/product?page=1", "/api/product?page=2"), refresher.hottest(3));

        hotKeys.down = false;
        hotKeys.top = List.of("/api/brand");
        assertEquals(List.of("/api/brand", "/api/product?page=1", "/api/product?page=2"), refresher.hottest(3),
                "topped up from local knowledge");
    }

    @Test
    void aPriceBoundaryReloadsOnlyAPageStillHeld() throws Exception {
        CatalogueRefresher refresher = refresher(1, 4, 3, 0);
        refresher.onWebServerReady(PORT);
        cache.held.add("/api/product?sale=1");

        refresher.reloadAt("/api/product?sale=1", clock.millis());
        refresher.reloadAt("/api/product?gone=1", clock.millis());
        refresher.reloadAt("/api/product?far=1", clock.millis() + Duration.ofHours(1).toMillis());

        await(() -> transport.sent.size() == 1, "the boundary reload");
        Thread.sleep(600);
        assertEquals(List.of("/api/product?sale=1"), transport.sent);
    }

    @Test
    void hitsAreCountedIntoTheSharedRanking() {
        CatalogueRefresher refresher = refresher(1, 4, 3, 0);
        refresher.recordHit("/api/brand");
        refresher.recordHit("/api/brand");
        refresher.recordHit("/api/category");
        refresher.flushHits();
        assertEquals(Map.of("/api/brand", 2L, "/api/category", 1L), new HashMap<>(hotKeys.added));
    }

    // ── Start-up ─────────────────────────────────────────────────────────────

    @Test
    void aReplicaStartingBesideAServingOneWarmsBeforeTakingTraffic() throws Exception {
        CatalogueRefresher refresher = refresher(2, 16, 3, 2);
        CatalogueWarmupHealthIndicator health = new CatalogueWarmupHealthIndicator(refresher);
        hotKeys.peerServing = true;
        hotKeys.top = List.of("/api/product?page=0", "/api/brand", "/api/category");
        transport.gate = new CountDownLatch(1);

        refresher.onWebServerReady(PORT);

        assertEquals(1, startupBumps.get(), "the start is announced before the warm-up loads");
        assertTrue(refresher.isHoldingTraffic());
        assertEquals(Status.OUT_OF_SERVICE, health.health().getStatus());
        assertTrue(hotKeys.heartbeats.isEmpty(), "a holding replica does not report itself serving");

        transport.gate.countDown();
        await(refresher::isWarm, "the warm-up");
        assertFalse(refresher.isHoldingTraffic());
        assertEquals(Status.UP, health.health().getStatus());
        assertEquals(Set.of("/api/product?page=0", "/api/brand"), Set.copyOf(transport.sent));
        await(() -> !hotKeys.heartbeats.isEmpty(), "it reports itself serving once warm");
    }

    @Test
    void theHoldNeverOutlastsItsLimit() {
        CatalogueRefresher refresher = refresher(1, 16, 3, 2);
        hotKeys.peerServing = true;
        hotKeys.top = List.of("/api/product?page=0");
        transport.gate = new CountDownLatch(1);
        refresher.onWebServerReady(PORT);
        assertTrue(refresher.isHoldingTraffic());

        clock.advance(Duration.ofSeconds(46));
        assertFalse(refresher.isHoldingTraffic(), "a stuck warm-up must not keep the replica out for good");
    }

    @Test
    void replicasStartingTogetherNeverBothHold() {
        CatalogueRefresher refresher = refresher(1, 16, 3, 2);
        hotKeys.peerServing = false;
        hotKeys.top = List.of("/api/product?page=0");
        transport.gate = new CountDownLatch(1);
        refresher.onWebServerReady(PORT);
        assertFalse(refresher.isHoldingTraffic(), "with no other replica serving, holding would leave the site without one");
    }

    @Test
    void withRedisDownAtStartNothingHolds() {
        CatalogueRefresher refresher = refresher(1, 16, 3, 2);
        hotKeys.down = true;
        cache.recent = List.of();
        refresher.onWebServerReady(PORT);
        assertFalse(refresher.isHoldingTraffic());
        assertTrue(refresher.isWarm(), "nothing to warm");
    }

    @Test
    void aFailingStartupBumpDoesNotStopTheWarmUp() {
        CatalogueRefresher refresher = new CatalogueRefresher(CatalogueCacheSettings.defaults(), auth, hotKeys, clock,
                transport, () -> { throw new IllegalStateException("redis down"); });
        started.add(refresher);
        assertDoesNotThrow(() -> refresher.onWebServerReady(PORT));
        assertTrue(refresher.isWarm());
    }
}
