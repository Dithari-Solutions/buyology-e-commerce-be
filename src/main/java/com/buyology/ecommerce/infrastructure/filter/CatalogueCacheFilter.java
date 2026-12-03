package com.buyology.ecommerce.infrastructure.filter;

import com.buyology.ecommerce.infrastructure.catalogue.CatalogueCacheSettings;
import com.buyology.ecommerce.infrastructure.catalogue.CatalogueCacheView;
import com.buyology.ecommerce.infrastructure.catalogue.CatalogueRefreshHooks;
import com.buyology.ecommerce.infrastructure.catalogue.CatalogueVersionView;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Long-lived response cache + real Cache-Control for the public catalogue reads.
 *
 * The storefront's hottest endpoints (/api/product/search and friends) cost 1-2s of pure server
 * time per request and, until this filter, every response left with Spring Security's default
 * {@code no-store} — so neither browsers nor any edge could ever reuse a byte.
 *
 * <h2>How long an entry lives</h2>
 *
 * <p>Until the catalogue changes. Every write to a catalogue table bumps a version shared by all
 * replicas through Redis ({@code CatalogueVersionService}, read every second), and an entry is current
 * only while the version it was loaded under is. So an entry can be served for many minutes when
 * nothing changes, and stops being served within about two seconds of a change anywhere.
 * <ul>
 *   <li><b>FRESH</b> — loaded under the current version, less than the soft TTL (10 min) ago: served
 *       as it is, {@code X-Catalogue-Cache: HIT}.</li>
 *   <li><b>AGED</b> — current version but past the soft TTL. No write path announced a change, so
 *       the body is almost certainly still right (the soft TTL is there for what no write path can
 *       announce: exchange rates, edits made straight in the database). Served at once, marked
 *       {@code STALE}, and reloaded in the background (stale-while-revalidate).</li>
 *   <li><b>CHANGED</b> — loaded under an older version: the catalogue has changed and this body may
 *       not show it. The request reloads it; a request arriving while a reload of the same key is
 *       already running waits up to {@link CatalogueCacheSettings#changeWait()} for it and is served
 *       the previous copy, marked {@code STALE}, only when the reload takes longer. Served stale, a
 *       client that polls the version and refetches would keep the old page until the next change, so
 *       a change is not left to the background.</li>
 *   <li><b>EXPIRED</b> — older than the hard TTL (30 min), or past a price change it quotes: never
 *       served.</li>
 * </ul>
 * A stale body leaves with {@code Cache-Control: no-cache}, so no browser keeps it.
 *
 * <p>When the version cannot be read (Redis down or slow beyond its trust window) the cache falls back
 * to exactly its old behaviour: a flat 60 s TTL, no stale serving, the {@code Age} header on hits.
 *
 * <p>Money is safe because the cart re-prices every line against the live discount window on every
 * read and order placement refuses a checkout whose total has gone UP since — not because the numbers
 * in here are fresh. That claim used to be made unconditionally and was false: until V60 a cart
 * line's price was frozen at add-to-cart and copied onto the order verbatim.
 *
 * <p>A flash sale does not switch this cache off. Bodies quoting a sale ARE stored, and an entry is
 * NEVER SERVED AT OR AFTER THE SALE'S OWN BOUNDARY ({@link #nextPriceChange}), fresh or stale — so the
 * server can never serve a sale price after the sale finished, nor a pre-sale price after it started.
 * The refresher reloads such a page just after the boundary, so the first visitor after it does not
 * wait. The flash-sale rail itself stays excluded below: it is nothing but countdowns, and it is cheap
 * because it only prices what is actually on sale.
 *
 * <p>What is left is a browser's own copy of a card, and it is bounded by THE SAME INSTANT as the
 * server entry: any response whose body quotes a sale boundary leaves with {@code max-age} cut to that
 * boundary and with no {@code stale-while-revalidate} at all. An ordinary page leaves with
 * {@code public, max-age=60, stale-while-revalidate=300}, as it always has: the server entry living
 * longer changes nothing about what a browser may keep.
 *
 * <p>Keyed by the full URI + query string (which carries lang/country/currency, so market variants
 * never mix). Memory is hard-bounded, because the cache key is attacker-influenced (any junk query
 * param mints a new key on a permitAll endpoint): bodies are tee-copied while STREAMING through (never
 * double-buffered), the copy is abandoned past {@link CatalogueCacheSettings#maxBodyBytes()}, and the
 * whole cache is capped by bytes as well as entries, evicting unservable entries first and then the
 * least recently used.
 *
 * <p>Loads are single-flight per key: simultaneous misses on one key wait for one load, and that wait is
 * bounded ({@link CatalogueCacheSettings#loadWait()}). A load runs the whole request chain, database
 * reads included, so an unbounded wait would let one stuck read park every later request for its key.
 * Hits take no lock at all, an unrelated key never waits, and a miss that outwaits the bound runs
 * uncached and says so with {@code X-Catalogue-Cache: BYPASS}.
 *
 * <p>Background reloads ({@code CatalogueRefresher}) are real requests to this JVM's own port, marked
 * with a secret header and accepted only from loopback; this filter answers them by loading the key
 * (or 204 when it is already fresh or loading).
 *
 * Only idempotent GETs on the public, user-independent catalogue paths are cached — the B2B
 * catalogue is excluded (matched on the DECODED path, so percent-encoding can't sneak past),
 * GPS-keyed requests (lat/lng query params, unique per caller) are passed through untouched,
 * and responses are only stored on synchronous HTTP 200 JSON. Nothing on the cache's own path throws:
 * a failure in the version, ranking or refresh machinery degrades to the flat TTL.
 */
@Component
public class CatalogueCacheFilter extends OncePerRequestFilter implements CatalogueCacheView {

    private static final Logger log = LoggerFactory.getLogger(CatalogueCacheFilter.class);

    static final String CACHE_HEADER = "X-Catalogue-Cache";
    private static final String CACHE_CONTROL_VALUE = "public, max-age=60, stale-while-revalidate=300";
    /** The browser's licence on an ordinary page; a sale-bounded one is cut below it. */
    private static final long BROWSER_MAX_AGE_MILLIS = 60_000;
    /** A stale body is shown once and kept by no one. */
    private static final String STALE_CACHE_CONTROL = "no-cache";
    /**
     * The JSON fields that make a body time-sensitive — see {@link #nextPriceChange(byte[])}.
     *
     * <p>Both ENDS of a sale, because a body can be wrong in both directions. A body serialised while
     * the sale runs stops being true when it ends; a body serialised BEFORE a scheduled sale starts
     * stops being true when it starts, and carries no end date at all to be bounded by.
     */
    private static final String[] PRICE_CHANGE_MARKERS = {"\"flashSaleEndsAt\"", "\"flashSaleStartsAt\""};

    enum State { FRESH, AGED, CHANGED, EXPIRED }

    /**
     * One stored response.
     *
     * @param storedAt       when its load STARTED: a body is never younger than the read behind it
     * @param priceChangesAt the next moment a price in this body changes ({@link Long#MAX_VALUE} when
     *                       it quotes no sale boundary at all). Nothing serves the entry at or past it.
     * @param version        the catalogue version when the load started, so a change committed during
     *                       the load still marks the entry as changed
     * @param localEpoch     likewise for this replica's own changes made while Redis was unreachable
     */
    static final class Entry {
        final byte[] body;
        final String contentType;
        final long storedAt;
        final long priceChangesAt;
        final long version;
        final long localEpoch;
        volatile long lastAccess;

        Entry(byte[] body, String contentType, long storedAt, long priceChangesAt, long version, long localEpoch) {
            this.body = body;
            this.contentType = contentType;
            this.storedAt = storedAt;
            this.priceChangesAt = priceChangesAt;
            this.version = version;
            this.localEpoch = localEpoch;
            this.lastAccess = storedAt;
        }
    }

    /** The version as seen at one moment, and whether it may be believed. */
    private record View(CatalogueVersionView.Snapshot snapshot, boolean trusted) {}

    private final CatalogueCacheSettings settings;
    private final CatalogueVersionView versions;
    private final CatalogueRefreshHooks hooks;
    private final Clock clock;

    private final Map<String, Entry> cache = new ConcurrentHashMap<>();
    /** The load running for each key; a request finding one waits on it instead of loading again. */
    private final Map<String, CompletableFuture<Entry>> loads = new ConcurrentHashMap<>();
    private final AtomicLong totalBytes = new AtomicLong();
    private final Object storeLock = new Object();

    /** Alone, as before versioning: flat TTL, no background work. */
    public CatalogueCacheFilter() {
        this(CatalogueCacheSettings.defaults(), CatalogueVersionView.OFFLINE, CatalogueRefreshHooks.NONE,
                Clock.systemUTC());
    }

    CatalogueCacheFilter(long loadWaitMillis) {
        this(CatalogueCacheSettings.defaults().withLoadWait(Duration.ofMillis(loadWaitMillis)),
                CatalogueVersionView.OFFLINE, CatalogueRefreshHooks.NONE, Clock.systemUTC());
    }

    /** Each collaborator is optional: without one, the cache runs on its old flat TTL. */
    @Autowired
    public CatalogueCacheFilter(ObjectProvider<CatalogueCacheSettings> settings,
                                ObjectProvider<CatalogueVersionView> versions,
                                ObjectProvider<CatalogueRefreshHooks> hooks) {
        this(settings.getIfAvailable(CatalogueCacheSettings::defaults),
                versions.getIfAvailable(() -> CatalogueVersionView.OFFLINE),
                hooks.getIfAvailable(() -> CatalogueRefreshHooks.NONE),
                Clock.systemUTC());
    }

    CatalogueCacheFilter(CatalogueCacheSettings settings, CatalogueVersionView versions,
                         CatalogueRefreshHooks hooks, Clock clock) {
        this.settings = settings;
        this.versions = versions;
        this.hooks = hooks;
        this.clock = clock;
        hooks.attach(this);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!"GET".equalsIgnoreCase(request.getMethod())) return true;
        String uri;
        try {
            // Spring routes on the decoded path; matching the raw URI would let %62%32%62
            // ("b2b") slip past the exclusion below.
            uri = URLDecoder.decode(request.getRequestURI(), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return true;
        }
        if (uri.startsWith("/api/product/b2b")) return true;      // B2B pricing is its own world
        if (uri.startsWith("/api/product/quick-delivery")) return true; // GPS-keyed, never re-hit
        // The flash-sale rail carries countdowns. Cached for a minute, a countdown read from it starts
        // up to a minute late and the rail keeps listing a sale that has ended; and the endpoint is
        // cheap, since it prices only the items actually on sale.
        if (uri.startsWith("/api/product/flash-sale")) return true;
        String query = request.getQueryString();
        if (query != null && (query.contains("lat=") || query.contains("lng="))) return true;
        return !(uri.startsWith("/api/product") || uri.startsWith("/api/category") || uri.equals("/api/brand"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String key = cacheKey(request);
        long now = clock.millis();
        View view = view();
        Entry entry = cache.get(key);
        State state = entry == null ? null : classify(entry, view, now);

        if (isInternalRefresh(request)) {
            refresh(request, response, filterChain, key, state);
            return;
        }
        recordHit(key);

        // A hit needs nothing from anyone else, so it never waits for a load.
        if (state == State.FRESH) {
            serve(response, entry, now, view, "HIT");
            return;
        }
        if (state == State.AGED) {
            serve(response, entry, now, view, "STALE");
            reloadInBackground(key);
            return;
        }
        if (state == State.EXPIRED) {
            // Reclaim on the read path too, not only under write pressure.
            evict(key, entry);
            entry = null;
        }
        // A miss, or a page the catalogue changed under. The changed copy is the fallback if a reload
        // already running takes too long.
        loadOrWait(request, response, filterChain, key, entry);
    }

    /**
     * Loads the key here, or, when a load of it is already running, waits for that one: up to
     * {@code changeWait} with a previous copy to fall back on, {@code loadWait} without.
     */
    private void loadOrWait(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain,
                            String key, Entry fallback) throws ServletException, IOException {
        CompletableFuture<Entry> mine = new CompletableFuture<>();
        CompletableFuture<Entry> running = loads.putIfAbsent(key, mine);
        if (running == null) {
            runLoad(request, response, filterChain, key, mine);
            return;
        }
        Duration wait = fallback != null ? settings.changeWait() : settings.loadWait();
        Entry loaded;
        boolean finished;
        try {
            loaded = running.get(wait.toMillis(), TimeUnit.MILLISECONDS);
            finished = true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            loaded = null;
            finished = false;
        } catch (TimeoutException | ExecutionException e) {
            loaded = null;
            finished = false;
        }

        long now = clock.millis();
        View view = view();
        if (loaded != null) {
            State state = classify(loaded, view, now);
            if (state == State.FRESH) {
                serve(response, loaded, now, view, "HIT");
                return;
            }
            if (state != State.EXPIRED) {
                // The catalogue changed again while it loaded. Still the newest copy there is.
                serve(response, loaded, now, view, "STALE");
                reloadInBackground(key);
                return;
            }
        }
        if (fallback != null && classify(fallback, view, now) != State.EXPIRED) {
            serve(response, fallback, now, view, "STALE");
            return;
        }
        if (finished && !Thread.currentThread().isInterrupted()) {
            // The load ahead finished with nothing to share (not a 200 JSON, too big, or it failed).
            // Load it here, as a request with no one ahead of it would, if no one else already is.
            CompletableFuture<Entry> again = new CompletableFuture<>();
            if (loads.putIfAbsent(key, again) == null) {
                runLoad(request, response, filterChain, key, again);
                return;
            }
        }
        // Straight through: nothing is stored, and no cacheable header is stamped, because the
        // sale boundary that bounds a stored body is never read on this path. The response keeps
        // Spring Security's default no-store.
        response.setHeader(CACHE_HEADER, "BYPASS");
        filterChain.doFilter(request, response);
    }

    /** Runs the load this request owns, and hands the result to everyone waiting on it. */
    private void runLoad(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain,
                         String key, CompletableFuture<Entry> mine) throws ServletException, IOException {
        Entry stored = null;
        try {
            stored = loadAndStore(request, response, filterChain, key);
        } finally {
            loads.remove(key, mine);
            mine.complete(stored);
        }
    }

    /**
     * Answers one of this replica's own background reloads: loads the key unless it is already fresh
     * or already loading. 204 when nothing was loaded.
     */
    private void refresh(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain,
                         String key, State state) throws ServletException, IOException {
        if (state == State.FRESH) {
            response.setHeader(CACHE_HEADER, "FRESH");
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
            return;
        }
        CompletableFuture<Entry> mine = new CompletableFuture<>();
        if (loads.putIfAbsent(key, mine) != null) {
            response.setHeader(CACHE_HEADER, "COALESCED");
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
            return;
        }
        response.setHeader(CACHE_HEADER, "REFRESH");
        runLoad(request, response, filterChain, key, mine);
    }

    private void serve(HttpServletResponse response, Entry entry, long now, View view, String label)
            throws IOException {
        entry.lastAccess = now;
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(entry.contentType);
        response.setContentLength(entry.body.length);
        if ("HIT".equals(label)) {
            response.setHeader("Cache-Control", cacheControlFor(entry, now));
            if (!view.trusted()) {
                // The flat-TTL mode, as before: downstream caches must not restart the clock. With the
                // version trusted the body is as current as a fresh load, and an Age past max-age would
                // make every browser treat a current page as already stale.
                response.setIntHeader("Age", (int) ((now - entry.storedAt) / 1000));
            }
        } else {
            response.setHeader("Cache-Control", STALE_CACHE_CONTROL);
        }
        response.setHeader(CACHE_HEADER, label);
        response.getOutputStream().write(entry.body);
    }

    /** Where an entry stands now. Never servable at or past its price change, whatever the version. */
    private State classify(Entry entry, View view, long now) {
        if (now >= entry.priceChangesAt) return State.EXPIRED;
        long age = now - entry.storedAt;
        boolean current = entry.version == view.snapshot().version()
                && entry.localEpoch == view.snapshot().localEpoch();
        if (!view.trusted()) {
            // Flat TTL, exactly as before versioning; nothing stale is served.
            return current && age < settings.degradedTtl().toMillis() ? State.FRESH : State.EXPIRED;
        }
        if (age >= settings.hardTtl().toMillis()) return State.EXPIRED;
        if (!current) return State.CHANGED;
        return age < settings.softTtl().toMillis() ? State.FRESH : State.AGED;
    }

    private View view() {
        try {
            return new View(versions.snapshot(), versions.isTrusted());
        } catch (RuntimeException e) {
            return new View(CatalogueVersionView.OFFLINE.snapshot(), false);
        }
    }

    private Entry loadAndStore(HttpServletRequest request, HttpServletResponse response,
                               FilterChain filterChain, String key) throws ServletException, IOException {
        long startedAt = clock.millis();
        // Read before the chain: a change committed while it runs must leave this entry marked changed.
        CatalogueVersionView.Snapshot loadedUnder = view().snapshot();

        TeeResponse tee = new TeeResponse(response, settings.maxBodyBytes());
        filterChain.doFilter(request, tee);
        tee.flushWriter();

        byte[] body = tee.copiedBody();
        String contentType = tee.getContentType();
        if (request.isAsyncStarted()
                || tee.getStatus() != HttpServletResponse.SC_OK
                || body == null || body.length == 0
                || contentType == null
                || !contentType.contains(MediaType.APPLICATION_JSON_VALUE)) {
            return null;
        }
        long priceChangesAt = nextPriceChange(body);
        long now = clock.millis();
        // A sale that ends within this request is not worth a cache entry; it would only be
        // served to nobody and then swept.
        if (priceChangesAt <= now) return null;

        Entry entry = new Entry(body, contentType, startedAt, priceChangesAt,
                loadedUnder.version(), loadedUnder.localEpoch());
        store(key, entry);
        if (priceChangesAt < Long.MAX_VALUE) {
            reloadAt(key, priceChangesAt);
            // The header was stamped at the first body byte, before the body existed to be
            // inspected. Best effort: if nothing has been flushed to the client yet — which is
            // every catalogue response that fits Tomcat's buffer, i.e. nearly all of them — cut
            // the browser's licence down to the price change too. Past commit this is a silent
            // no-op and the flat directive stands.
            //
            // Bounded by the PRICE CHANGE, not by this entry's expiry, and that is the whole fix:
            // the old test was `expiresAt < now + TTL`, so a sale ending 70 seconds from now — just
            // outside the TTL — left the flat directive in place and handed the browser
            // max-age=60 plus stale-while-revalidate=300. That licenses it to re-show the sale
            // price past the end and then serve it stale for five minutes more. The card said 750
            // while the basket stamped 1000, with no 409 to catch it because the line was never
            // stamped at 750 — the same inversion this cache exists to avoid, relocated into the
            // browser.
            if (!response.isCommitted()) {
                response.setHeader("Cache-Control",
                        cacheControl(Math.min(BROWSER_MAX_AGE_MILLIS, priceChangesAt - now)));
            }
        }
        return entry;
    }

    // ── What the refresher may ask ───────────────────────────────────────────

    @Override
    public boolean needsReload(String key) {
        Entry entry = cache.get(key);
        return entry == null || classify(entry, view(), clock.millis()) != State.FRESH;
    }

    @Override
    public boolean holds(String key) {
        return cache.containsKey(key);
    }

    @Override
    public List<String> recentKeys(int limit) {
        return cache.entrySet().stream()
                .sorted(Comparator.comparingLong((Map.Entry<String, Entry> e) -> e.getValue().lastAccess).reversed())
                .limit(limit)
                .map(Map.Entry::getKey)
                .toList();
    }

    // ── Hooks, none of which may fail a request ──────────────────────────────

    private boolean isInternalRefresh(HttpServletRequest request) {
        try {
            return hooks.isInternalRefresh(request);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private void reloadInBackground(String key) {
        try {
            hooks.reloadInBackground(key);
        } catch (RuntimeException e) {
            log.debug("Could not queue a catalogue reload: {}", e.toString());
        }
    }

    private void reloadAt(String key, long atMillis) {
        try {
            hooks.reloadAt(key, atMillis);
        } catch (RuntimeException e) {
            log.debug("Could not schedule a catalogue reload: {}", e.toString());
        }
    }

    private void recordHit(String key) {
        try {
            hooks.recordHit(key);
        } catch (RuntimeException e) {
            // Ranking only.
        }
    }

    /**
     * The soonest moment a price in this body changes — the nearest {@code flashSaleEndsAt} or
     * {@code flashSaleStartsAt} it quotes — or {@link Long#MAX_VALUE} when it quotes neither.
     *
     * <p>This is what lets a sale body be cached safely. Creating or editing a sale is a write and
     * bumps the catalogue version, but a sale STARTING or ENDING is only a moment passing, which no
     * write announces — so the only honest bound on an entry quoting a sale is the sale's own boundary,
     * read back out of the bytes we just served.
     *
     * <p>BOTH boundaries, because a body can be stale in both directions. The end was obvious: a
     * stored sale price outliving its sale. The start is the same bug walking backwards and was missed
     * — a body serialised a minute before a sale begins quotes the PRE-sale price and carries no
     * {@code flashSaleEndsAt} at all, so it used to get the full TTL and the flat directive. For up to
     * about six minutes after the sale began, cards showed the old price while the cart charged the
     * new one. The direction favours the customer, but the sale visibly fails to start on the busiest
     * surface in the shop and the card disagrees with the basket, which is the thing this whole
     * changeset exists to prevent.
     *
     * <p>A substring scan rather than parsing the JSON: it runs once per MISS on a body already
     * fully buffered, the fields are emitted only by the serializer (so they cannot appear in product
     * text), and an unparseable value is treated as "expires immediately" rather than as absent —
     * failing towards a shorter cache life is the only safe direction here.
     */
    static long nextPriceChange(byte[] body) {
        String json = new String(body, StandardCharsets.UTF_8);
        long soonest = Long.MAX_VALUE;
        for (String marker : PRICE_CHANGE_MARKERS) {
            soonest = Math.min(soonest, nearest(json, marker));
        }
        return soonest;
    }

    /** The nearest instant one marker carries, or {@link Long#MAX_VALUE} when the body has none. */
    private static long nearest(String json, String fieldMarker) {
        long earliest = Long.MAX_VALUE;
        int from = 0;
        while (true) {
            int marker = json.indexOf(fieldMarker, from);
            if (marker < 0) return earliest;
            int cursor = marker + fieldMarker.length();
            while (cursor < json.length() && (json.charAt(cursor) == ':' || json.charAt(cursor) == ' ')) {
                cursor++;
            }
            // An ISO instant, which is what this API serializes
            // (ObjectMapperConfig disables WRITE_DATES_AS_TIMESTAMPS). Anything else — a numeric
            // epoch, a null, a truncated body — is treated as "expires now" rather than as absent, so
            // a change in date serialization cannot quietly turn this bound off.
            if (cursor >= json.length() || json.charAt(cursor) != '"') return 0;
            int valueEnd = json.indexOf('"', cursor + 1);
            if (valueEnd < 0) return 0;
            try {
                earliest = Math.min(earliest,
                        Instant.parse(json.substring(cursor + 1, valueEnd)).toEpochMilli());
            } catch (DateTimeParseException e) {
                return 0;
            }
            from = valueEnd + 1;
        }
    }

    /**
     * The header for a cache HIT, bounded by the same instant the entry is: the next price change,
     * never past it, and no stale window when there is one.
     *
     * <p>The previous form asked whether the ENTRY's life had been shortened, which is not the same
     * question. An entry storing a sale that ends in two hours is bounded by the TTL, not by the sale,
     * so it looked ordinary and was served with the flat {@code max-age=60,
     * stale-while-revalidate=300} — including on the hit that lands ten seconds before the sale ends.
     * The server never serves a stale price and the browser then does, for up to six minutes.
     */
    private static String cacheControlFor(Entry entry, long now) {
        return entry.priceChangesAt == Long.MAX_VALUE
                ? CACHE_CONTROL_VALUE
                : cacheControl(Math.min(BROWSER_MAX_AGE_MILLIS, entry.priceChangesAt - now));
    }

    /**
     * A sale-bounded header: max-age only as far as the prices in this body hold, and NO
     * {@code stale-while-revalidate} — the whole point is that this copy stops being showable when
     * those prices change, and a stale-serving window would hand it another five minutes.
     */
    private static String cacheControl(long remainingMillis) {
        return "public, max-age=" + Math.max(1, remainingMillis / 1000);
    }

    private static String cacheKey(HttpServletRequest request) {
        String query = request.getQueryString();
        return query == null ? request.getRequestURI() : request.getRequestURI() + "?" + query;
    }

    /** Can never be served again, in any mode: past its price change or its hard TTL. */
    private boolean unservable(Entry entry, long now) {
        return now >= entry.priceChangesAt || now - entry.storedAt >= settings.hardTtl().toMillis();
    }

    private void evict(String key, Entry entry) {
        if (cache.remove(key, entry)) totalBytes.addAndGet(-entry.body.length);
    }

    /** Bounded put: unservable entries first, then the least recently used, until both budgets fit. */
    private void store(String key, Entry entry) {
        synchronized (storeLock) {
            long now = clock.millis();
            if (!fits(key, entry)) {
                cache.entrySet().removeIf(e -> {
                    if (unservable(e.getValue(), now)) {
                        totalBytes.addAndGet(-e.getValue().body.length);
                        return true;
                    }
                    return false;
                });
            }
            while (!fits(key, entry)) {
                var coldest = cache.entrySet().stream()
                        .min(Comparator.comparingLong((Map.Entry<String, Entry> e) -> e.getValue().lastAccess))
                        .orElse(null);
                if (coldest == null) break;
                evict(coldest.getKey(), coldest.getValue());
            }
            Entry previous = cache.put(key, entry);
            totalBytes.addAndGet(entry.body.length - (previous == null ? 0 : previous.body.length));
        }
    }

    private boolean fits(String key, Entry entry) {
        Entry existing = cache.get(key);
        int entries = cache.size() + (existing == null ? 1 : 0);
        long bytes = totalBytes.get() + entry.body.length - (existing == null ? 0 : existing.body.length);
        return entries <= settings.maxEntries() && bytes <= settings.maxTotalBytes();
    }

    /**
     * Streams the response through untouched while copying the first {@code limit} bytes.
     * Past the limit the copy is abandoned (the response itself is unaffected) — so heap cost
     * is min(body, limit) and huge responses keep streaming exactly as before this filter.
     */
    private static final class TeeResponse extends HttpServletResponseWrapper {
        private final int limit;
        private ByteArrayOutputStream copy = new ByteArrayOutputStream(16 * 1024);
        private ServletOutputStream stream;
        private PrintWriter writer;

        TeeResponse(HttpServletResponse response, int limit) {
            super(response);
            this.limit = limit;
        }

        @Override
        public ServletOutputStream getOutputStream() throws IOException {
            if (stream == null) {
                ServletOutputStream target = super.getOutputStream();
                stream = new ServletOutputStream() {
                    @Override public boolean isReady() { return target.isReady(); }
                    @Override public void setWriteListener(WriteListener listener) { target.setWriteListener(listener); }
                    @Override public void write(int b) throws IOException {
                        decideCacheHeader();
                        target.write(b);
                        tee(new byte[]{(byte) b}, 0, 1);
                    }
                    @Override public void write(byte[] b, int off, int len) throws IOException {
                        decideCacheHeader();
                        target.write(b, off, len);
                        tee(b, off, len);
                    }
                    @Override public void flush() throws IOException { target.flush(); }
                    @Override public void close() throws IOException { target.close(); }
                };
            }
            return stream;
        }

        @Override
        public PrintWriter getWriter() throws IOException {
            if (writer == null) {
                String enc = getCharacterEncoding() != null ? getCharacterEncoding() : StandardCharsets.UTF_8.name();
                writer = new PrintWriter(new OutputStreamWriter(getOutputStream(), enc));
            }
            return writer;
        }

        /**
         * Runs once, just before the first body byte reaches the wire: status and content type
         * are final by then but nothing is committed yet, so this is the only safe moment to
         * stamp the cacheable header (post-chain would be after commit, a silent no-op).
         * Non-200/non-JSON responses keep Spring Security's default no-store.
         */
        private boolean headerDecided;

        private void decideCacheHeader() {
            if (headerDecided) return;
            headerDecided = true;
            String ct = getContentType();
            if (getStatus() == HttpServletResponse.SC_OK && ct != null
                    && ct.contains(MediaType.APPLICATION_JSON_VALUE)) {
                setHeader("Cache-Control", CACHE_CONTROL_VALUE);
            }
        }

        private void tee(byte[] b, int off, int len) {
            if (copy == null) return;
            if (copy.size() + len > limit) {
                copy = null; // over budget: this response won't be cached
                return;
            }
            copy.write(b, off, len);
        }

        void flushWriter() {
            if (writer != null) writer.flush();
        }

        byte[] copiedBody() {
            return copy == null ? null : copy.toByteArray();
        }
    }
}
