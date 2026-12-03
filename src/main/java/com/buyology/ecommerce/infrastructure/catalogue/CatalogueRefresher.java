package com.buyology.ecommerce.infrastructure.catalogue;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.web.context.WebServerInitializedEvent;
import org.springframework.context.event.EventListener;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * Keeps the catalogue cache loaded so visitors do not wait on the database.
 *
 * <ul>
 *   <li><b>Stale-while-revalidate.</b> A visitor served a stale entry triggers one background reload
 *       of that key. Single-flight: a key already queued or loading is not queued again.</li>
 *   <li><b>Refresh-ahead.</b> Shortly after the catalogue version changes, the hottest keys
 *       ({@link CatalogueCacheSettings#refreshAheadKeys()}) that need it are reloaded, so the next
 *       visitor to each finds it current.</li>
 *   <li><b>Price boundaries.</b> A body quoting a sale boundary is reloaded just after it.</li>
 *   <li><b>Warm-up.</b> When the web server starts, the hottest keys are loaded. While that runs, and
 *       for at most {@link CatalogueCacheSettings#warmupHold()}, {@link CatalogueWarmupHealthIndicator}
 *       reports the replica out of service so HAProxy keeps sending traffic to the other one. The hold
 *       only happens when another replica has reported serving in the last few seconds: when both
 *       start together, neither holds, so the site is never left without a backend.</li>
 * </ul>
 *
 * <p>A reload is a real GET to this JVM's own port with {@link CatalogueRefreshAuth#HEADER}: the same
 * filters, security (anonymous: no user identity), controller and serialisation a visitor gets, and the
 * cache filter stores the result. It is bounded: {@link CatalogueCacheSettings#refreshThreads()}
 * concurrent reloads, a queue of {@link CatalogueCacheSettings#refreshQueue()} past which reloads are
 * dropped (the next visitor will trigger it again), and a timeout per reload.
 *
 * <p>Which keys are hot is shared across replicas in Redis ({@link CatalogueHotKeys}); without Redis
 * the cache's own recent keys stand in. Nothing here throws to a request thread.
 */
public class CatalogueRefresher implements CatalogueRefreshHooks, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(CatalogueRefresher.class);

    /** Distinct keys counted between flushes; beyond it, new keys wait for the next interval. */
    private static final int MAX_PENDING_HITS = 4096;
    /** Keys sent to the shared ranking per flush, most requested first. */
    private static final int MAX_FLUSHED_HITS = 512;
    private static final long HEARTBEAT_MILLIS = 5_000;
    /** A heartbeat younger than this means another replica is serving. Startup takes minutes. */
    private static final long PEER_FRESHNESS_MILLIS = 15_000;
    /** How long after a price boundary its reload runs. */
    private static final long BOUNDARY_LAG_MILLIS = 500;
    private static final long FAILURE_LOG_INTERVAL_MILLIS = 60_000;

    /** Sends a reload. Returns the HTTP status. */
    @FunctionalInterface
    public interface Transport {
        int get(int port, String pathAndQuery, String token, Duration timeout) throws Exception;
    }

    private final CatalogueCacheSettings settings;
    private final CatalogueRefreshAuth auth;
    private final CatalogueHotKeys hotKeys;
    private final Clock clock;
    private final Transport transport;
    private final Runnable beforeWarmup;
    private final ThreadPoolExecutor workers;
    private final ScheduledExecutorService timer;
    private final String instanceId;

    private final Set<String> queued = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, LongAdder> pendingHits = new ConcurrentHashMap<>();
    private final Set<String> boundaryTimers = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean refreshAheadScheduled = new AtomicBoolean();
    private final AtomicBoolean started = new AtomicBoolean();
    private volatile CatalogueCacheView cache = CatalogueCacheView.EMPTY;
    private volatile int port = -1;
    private volatile long holdUntilMillis;
    private volatile boolean warm;
    private volatile long lastFailureLogMillis = Long.MIN_VALUE / 2;

    /**
     * @param beforeWarmup run once the web server is up and before the warm-up loads; in production a
     *                     version bump, so every replica hears that this one started (a deploy can
     *                     change what the catalogue returns) and the warm-up is stored against it
     */
    public CatalogueRefresher(CatalogueCacheSettings settings, CatalogueRefreshAuth auth, CatalogueHotKeys hotKeys,
                              Clock clock, Transport transport, Runnable beforeWarmup) {
        this.settings = settings;
        this.auth = auth;
        this.hotKeys = hotKeys;
        this.clock = clock;
        this.transport = transport;
        this.beforeWarmup = beforeWarmup;
        this.workers = new ThreadPoolExecutor(settings.refreshThreads(), settings.refreshThreads(),
                60, TimeUnit.SECONDS, new ArrayBlockingQueue<>(settings.refreshQueue()),
                daemonThreads("catalogue-refresh-"), new ThreadPoolExecutor.AbortPolicy());
        this.workers.allowCoreThreadTimeOut(true);
        this.timer = Executors.newSingleThreadScheduledExecutor(daemonThreads("catalogue-refresh-timer-"));
        this.instanceId = hostName() + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** The loopback transport used in production. */
    public static Transport loopback() {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        return (port, pathAndQuery, token, timeout) -> {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + pathAndQuery))
                    .timeout(timeout)
                    .header(CatalogueRefreshAuth.HEADER, token)
                    .header("Accept", "application/json")
                    .GET()
                    .build();
            return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        };
    }

    /** Starts the periodic work: flushing hit counts and the serving heartbeat. */
    public void start() {
        timer.scheduleWithFixedDelay(this::flushHitsQuietly, settings.hotKeyFlush().toMillis(),
                settings.hotKeyFlush().toMillis(), TimeUnit.MILLISECONDS);
        timer.scheduleWithFixedDelay(this::heartbeatQuietly, HEARTBEAT_MILLIS, HEARTBEAT_MILLIS, TimeUnit.MILLISECONDS);
    }

    @Override
    public void destroy() {
        timer.shutdownNow();
        workers.shutdownNow();
        try {
            hotKeys.leave(instanceId);
        } catch (RuntimeException ignored) {
            // The heartbeat lapses on its own within seconds.
        }
    }

    // ── Hooks the cache calls ────────────────────────────────────────────────

    @Override
    public boolean isInternalRefresh(HttpServletRequest request) {
        return auth.isInternalRefresh(request);
    }

    @Override
    public void attach(CatalogueCacheView cache) {
        this.cache = cache;
    }

    @Override
    public void reloadInBackground(String key) {
        submit(key, null);
    }

    @Override
    public void reloadAt(String key, long atMillis) {
        long delay = atMillis - clock.millis() + BOUNDARY_LAG_MILLIS;
        if (delay < 0 || delay > settings.hardTtl().toMillis()) return;
        String marker = key + '@' + atMillis;
        if (boundaryTimers.size() >= settings.maxEntries() * 2 || !boundaryTimers.add(marker)) return;
        try {
            timer.schedule(() -> {
                boundaryTimers.remove(marker);
                // Only what the cache still holds: a page nobody has asked for since is not worth a load.
                if (cache.holds(key) && cache.needsReload(key)) submit(key, null);
            }, delay, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException shuttingDown) {
            boundaryTimers.remove(marker);
        }
    }

    @Override
    public void recordHit(String key) {
        LongAdder counter = pendingHits.get(key);
        if (counter == null) {
            if (pendingHits.size() >= MAX_PENDING_HITS) return;
            counter = pendingHits.computeIfAbsent(key, k -> new LongAdder());
        }
        counter.increment();
    }

    // ── Version changes ──────────────────────────────────────────────────────

    /** Called when the catalogue version changes: one refresh-ahead pass, shortly. */
    public void onVersionChanged() {
        if (!refreshAheadScheduled.compareAndSet(false, true)) return;
        try {
            timer.schedule(this::refreshAheadQuietly, settings.refreshAheadDelay().toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException shuttingDown) {
            refreshAheadScheduled.set(false);
        }
    }

    private void refreshAheadQuietly() {
        try {
            refreshAhead();
        } catch (RuntimeException unexpected) {
            log.warn("Catalogue refresh-ahead failed: {}", unexpected.toString());
        }
    }

    /** Reloads the hottest keys that need it. A bump during the pass schedules the next pass. */
    void refreshAhead() {
        refreshAheadScheduled.set(false);
        if (port <= 0) return;
        int queuedNow = 0;
        for (String key : hottest(settings.refreshAheadKeys())) {
            if (cache.needsReload(key) && submit(key, null)) queuedNow++;
        }
        log.debug("Catalogue refresh-ahead queued {} reloads", queuedNow);
    }

    // ── Start-up ─────────────────────────────────────────────────────────────

    @EventListener
    public void onWebServerInitialized(WebServerInitializedEvent event) {
        if (event.getApplicationContext().getServerNamespace() != null) return; // a management port
        onWebServerReady(event.getWebServer().getPort());
    }

    /** The web server is accepting connections on {@code port}: bump, decide the hold, warm up. */
    public void onWebServerReady(int port) {
        if (port <= 0 || !started.compareAndSet(false, true)) return;
        this.port = port;
        try {
            beforeWarmup.run();
        } catch (RuntimeException e) {
            log.warn("Catalogue start-up bump failed: {}", e.toString());
        }
        long now = clock.millis();
        boolean peerServing;
        try {
            peerServing = hotKeys.otherReplicaServing(instanceId, now - PEER_FRESHNESS_MILLIS);
        } catch (RuntimeException e) {
            peerServing = false; // Unknown: never risk holding both replicas out of service.
        }
        if (peerServing && !settings.warmupHold().isZero()) {
            holdUntilMillis = now + settings.warmupHold().toMillis();
        }
        warmUp(now);
    }

    private void warmUp(long began) {
        List<String> keys = hottest(settings.warmupKeys());
        if (keys.isEmpty()) {
            warmed(began, 0);
            return;
        }
        AtomicInteger remaining = new AtomicInteger(keys.size());
        Runnable oneDone = () -> {
            if (remaining.decrementAndGet() == 0) warmed(began, keys.size());
        };
        for (String key : keys) {
            if (!submit(key, oneDone)) oneDone.run();
        }
    }

    private void warmed(long began, int keys) {
        if (warm) return;
        warm = true;
        log.info("Catalogue cache warm: {} keys in {} ms", keys, clock.millis() - began);
        heartbeatQuietly();
    }

    /** True while this replica should be kept out of the load balancer to finish warming. */
    public boolean isHoldingTraffic() {
        return !warm && clock.millis() < holdUntilMillis;
    }

    public boolean isWarm() {
        return warm;
    }

    // ── Background work ──────────────────────────────────────────────────────

    /** Queues one reload unless the key is already queued or loading. */
    boolean submit(String key, Runnable onDone) {
        int target = port;
        if (target <= 0 || key == null || !queued.add(key)) return false;
        try {
            workers.execute(() -> {
                try {
                    reload(target, key);
                } finally {
                    queued.remove(key);
                    if (onDone != null) onDone.run();
                }
            });
            return true;
        } catch (RejectedExecutionException full) {
            queued.remove(key);
            return false;
        }
    }

    private void reload(int target, String key) {
        try {
            int status = transport.get(target, key, auth.token(), settings.refreshTimeout());
            if (status != 200 && status != 204) {
                log.debug("Catalogue reload of {} answered {}", key, status);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            long now = clock.millis();
            if (now - lastFailureLogMillis >= FAILURE_LOG_INTERVAL_MILLIS) {
                lastFailureLogMillis = now;
                log.warn("Catalogue background reload failed ({}): {}", key, e.toString());
            }
        }
    }

    /** The hottest keys: the shared ranking, topped up with this replica's own recent keys. */
    List<String> hottest(int limit) {
        Set<String> keys = new LinkedHashSet<>();
        try {
            keys.addAll(hotKeys.top(limit, clock.millis()));
        } catch (RuntimeException e) {
            log.debug("Shared catalogue ranking unavailable: {}", e.toString());
        }
        if (keys.size() < limit) {
            for (String key : cache.recentKeys(limit)) {
                if (keys.size() >= limit) break;
                keys.add(key);
            }
        }
        return new ArrayList<>(keys);
    }

    private void flushHitsQuietly() {
        try {
            flushHits();
        } catch (RuntimeException e) {
            log.debug("Could not flush catalogue hit counts: {}", e.toString());
        }
    }

    void flushHits() {
        if (pendingHits.isEmpty()) return;
        Map<String, Long> batch = new HashMap<>();
        for (String key : List.copyOf(pendingHits.keySet())) {
            LongAdder counter = pendingHits.remove(key);
            if (counter != null) batch.put(key, counter.sum());
        }
        if (batch.size() > MAX_FLUSHED_HITS) {
            Map<String, Long> top = new HashMap<>();
            batch.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .limit(MAX_FLUSHED_HITS)
                    .forEach(e -> top.put(e.getKey(), e.getValue()));
            batch = top;
        }
        hotKeys.add(batch, clock.millis());
    }

    private void heartbeatQuietly() {
        if (port <= 0 || isHoldingTraffic()) return;
        try {
            hotKeys.heartbeat(instanceId, clock.millis());
        } catch (RuntimeException e) {
            log.debug("Catalogue heartbeat failed: {}", e.toString());
        }
    }

    int inFlight() {
        return queued.size();
    }

    private static ThreadFactory daemonThreads(String prefix) {
        AtomicInteger n = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + n.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    /** Docker sets HOSTNAME to the container id. No lookup: getLocalHost can stall on DNS. */
    private static String hostName() {
        String host = System.getenv("HOSTNAME");
        return host == null || host.isBlank() ? "replica" : host;
    }
}
