package com.buyology.ecommerce.infrastructure.catalogue;

import java.time.Duration;

/**
 * Every number the catalogue cache runs on, in one place.
 *
 * <p>The defaults are the production values. {@link CatalogueCacheConfig} reads overrides from
 * {@code app.catalogue-cache.*}; none of them is wired to an environment variable, because none of
 * them should need changing outside a code review.
 *
 * @param softTtl          how long an entry is served as-is while the catalogue version is unchanged.
 *                         Past it, the entry is still served once and reloaded behind the visitor. It
 *                         exists for what no write path can announce: exchange rates, edits made
 *                         straight in the database.
 * @param hardTtl          nothing older than this is ever served, stale or not.
 * @param degradedTtl      the entry life while the version cannot be read (Redis down or slow): the
 *                         flat TTL this cache had before versioning, with no stale serving at all.
 * @param maxEntries       entry budget. The key is attacker-influenced, so this is a hard cap.
 * @param maxTotalBytes    byte budget across all entries.
 * @param maxBodyBytes     a body larger than this streams through uncached.
 * @param loadWait         how long a miss waits for a load of the same key already running elsewhere.
 * @param changeWait       how long a request for a page the catalogue has changed under waits for a
 *                         reload already running, before it is served the previous copy instead.
 * @param pollInterval     how often each replica reads the shared version.
 * @param bumpCoalesce     a bump waits this long for others to join it.
 * @param stockBumpDelay   a change that only moves stock counts (an order, a cancellation) waits this
 *                         long instead, so a run of orders invalidates the cache once rather than once
 *                         a second. Any other change in the meantime brings the bump forward.
 * @param minBumpInterval  and at most one bump is written per this interval.
 * @param trustWindow      how long a successful read of the version is trusted for.
 * @param refreshThreads   background reload concurrency per replica.
 * @param refreshQueue     background reloads waiting beyond that; more are dropped.
 * @param refreshTimeout   one background reload, end to end.
 * @param refreshAheadKeys how many of the hottest keys are reloaded right after a bump.
 * @param refreshAheadDelay a bump waits this long before its refresh-ahead pass, so a burst of
 *                         edits costs one pass.
 * @param warmupKeys       how many of the hottest keys a replica loads when it starts.
 * @param warmupHold       how long a starting replica may report itself out of service while it
 *                         warms, when another replica is serving. Zero disables the hold.
 * @param hotKeyFlush      how often local hit counts are added to the shared ranking.
 * @param hotKeyMax        the shared ranking keeps this many keys.
 */
public record CatalogueCacheSettings(
        Duration softTtl,
        Duration hardTtl,
        Duration degradedTtl,
        int maxEntries,
        long maxTotalBytes,
        int maxBodyBytes,
        Duration loadWait,
        Duration changeWait,
        Duration pollInterval,
        Duration bumpCoalesce,
        Duration stockBumpDelay,
        Duration minBumpInterval,
        Duration trustWindow,
        int refreshThreads,
        int refreshQueue,
        Duration refreshTimeout,
        int refreshAheadKeys,
        Duration refreshAheadDelay,
        int warmupKeys,
        Duration warmupHold,
        Duration hotKeyFlush,
        int hotKeyMax) {

    /**
     * The production values.
     *
     * <p>Sizing: the JVM gets 75% of the host's memory ({@code -XX:MaxRAMPercentage=75.0} in the
     * Dockerfile, and docker-compose.app.yml sets no container limit). The hosts' memory is not
     * recorded anywhere in the repository, so the budget is sized for the smallest plausible host: 64 MB
     * is about 2% of the 3 GB heap a 4 GB host gives. It was 48 MB for 256 entries when an entry lived
     * a minute; entries now live up to half an hour, so the key count rises more than the bytes do,
     * because most of the new keys are product pages of a few tens of kilobytes.
     */
    public static CatalogueCacheSettings defaults() {
        return new CatalogueCacheSettings(
                Duration.ofMinutes(10),
                Duration.ofMinutes(30),
                Duration.ofSeconds(60),
                1024,
                64L * 1024 * 1024,
                768_000,
                Duration.ofSeconds(5),
                Duration.ofSeconds(2),
                Duration.ofSeconds(1),
                Duration.ofMillis(500),
                Duration.ofSeconds(15),
                Duration.ofSeconds(1),
                Duration.ofSeconds(10),
                3,
                256,
                Duration.ofSeconds(30),
                48,
                Duration.ofSeconds(2),
                48,
                Duration.ofSeconds(45),
                Duration.ofSeconds(30),
                2000);
    }

    /** As this, with a different wait for a running load. Tests only. */
    public CatalogueCacheSettings withLoadWait(Duration wait) {
        return new CatalogueCacheSettings(softTtl, hardTtl, degradedTtl, maxEntries, maxTotalBytes,
                maxBodyBytes, wait, changeWait, pollInterval, bumpCoalesce, stockBumpDelay, minBumpInterval,
                trustWindow, refreshThreads, refreshQueue, refreshTimeout, refreshAheadKeys, refreshAheadDelay,
                warmupKeys, warmupHold, hotKeyFlush, hotKeyMax);
    }

    /** As this, with other entry budgets. Tests only. */
    public CatalogueCacheSettings withBudget(int entries, long bytes) {
        return new CatalogueCacheSettings(softTtl, hardTtl, degradedTtl, entries, bytes,
                maxBodyBytes, loadWait, changeWait, pollInterval, bumpCoalesce, stockBumpDelay, minBumpInterval,
                trustWindow, refreshThreads, refreshQueue, refreshTimeout, refreshAheadKeys, refreshAheadDelay,
                warmupKeys, warmupHold, hotKeyFlush, hotKeyMax);
    }

    /** As this, with other bump timings. Tests only. */
    public CatalogueCacheSettings withBumpTiming(Duration coalesce, Duration stockDelay, Duration minInterval) {
        return new CatalogueCacheSettings(softTtl, hardTtl, degradedTtl, maxEntries, maxTotalBytes,
                maxBodyBytes, loadWait, changeWait, pollInterval, coalesce, stockDelay, minInterval,
                trustWindow, refreshThreads, refreshQueue, refreshTimeout, refreshAheadKeys, refreshAheadDelay,
                warmupKeys, warmupHold, hotKeyFlush, hotKeyMax);
    }

    /** As this, with other waits for a page the catalogue changed under. Tests only. */
    public CatalogueCacheSettings withChangeWait(Duration wait) {
        return new CatalogueCacheSettings(softTtl, hardTtl, degradedTtl, maxEntries, maxTotalBytes,
                maxBodyBytes, loadWait, wait, pollInterval, bumpCoalesce, stockBumpDelay, minBumpInterval,
                trustWindow, refreshThreads, refreshQueue, refreshTimeout, refreshAheadKeys, refreshAheadDelay,
                warmupKeys, warmupHold, hotKeyFlush, hotKeyMax);
    }

    /** As this, with other background reload and warm-up sizes. Tests only. */
    public CatalogueCacheSettings withRefresh(int threads, int queue, int aheadKeys, Duration aheadDelay,
                                              int warmup, Duration hold) {
        return new CatalogueCacheSettings(softTtl, hardTtl, degradedTtl, maxEntries, maxTotalBytes,
                maxBodyBytes, loadWait, changeWait, pollInterval, bumpCoalesce, stockBumpDelay, minBumpInterval,
                trustWindow, threads, queue, refreshTimeout, aheadKeys, aheadDelay,
                warmup, hold, hotKeyFlush, hotKeyMax);
    }
}
