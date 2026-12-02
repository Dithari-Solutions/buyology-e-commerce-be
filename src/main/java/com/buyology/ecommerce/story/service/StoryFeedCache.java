package com.buyology.ecommerce.story.service;

import com.buyology.ecommerce.common.enums.Language;
import com.buyology.ecommerce.story.dto.StorySummaryResponse;
import java.time.Clock;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Three public language snapshots, never containing a user's likes. Cold loads are coalesced, but a
 * reader waits for another thread's load only for a bounded time: after that it takes the expired
 * snapshot, or loads for itself when there is none. An invalidated snapshot is gone, never served stale.
 */
final class StoryFeedCache {
    private static final long TTL_MS = 60_000;
    /** A normal load takes well under a second. */
    private static final long DEFAULT_WAIT_MS = 3_000;
    /** Media links in a snapshot are presigned for two hours, so an old one must not outlive them. */
    private static final long MAX_STALE_MS = 3_600_000;
    private record Entry(List<StorySummaryResponse> stories, long expiresAt) {}
    private final Clock clock;
    private final long waitMillis;
    private final Map<Language, Entry> entries = new EnumMap<>(Language.class);
    private final Map<Language, ReentrantLock> locks = new EnumMap<>(Language.class);
    /** Moves on every invalidation, so a load that began before an edit cannot store what it read. */
    private long generation;

    StoryFeedCache() { this(Clock.systemUTC()); }
    StoryFeedCache(Clock clock) { this(clock, DEFAULT_WAIT_MS); }
    StoryFeedCache(Clock clock, long waitMillis) {
        this.clock = clock;
        this.waitMillis = waitMillis;
        for (Language language : Language.values()) locks.put(language, new ReentrantLock());
    }
    List<StorySummaryResponse> get(Language language, Supplier<List<StorySummaryResponse>> load) {
        Entry hit = entry(language);
        if (isFresh(hit)) return hit.stories();
        ReentrantLock lock = locks.get(language);
        if (!acquire(lock)) {
            Entry stale = entry(language);
            boolean usable = stale != null && clock.millis() < stale.expiresAt() + MAX_STALE_MS;
            return usable ? stale.stories() : loadAndStore(language, load);
        }
        try {
            hit = entry(language);
            return isFresh(hit) ? hit.stories() : loadAndStore(language, load);
        } finally {
            lock.unlock();
        }
    }
    /** Never waits for a load in flight, so an edit cannot hang behind a stuck one. */
    void invalidate() {
        synchronized (entries) { generation++; entries.clear(); }
    }
    private List<StorySummaryResponse> loadAndStore(Language language, Supplier<List<StorySummaryResponse>> load) {
        long startedAt;
        synchronized (entries) { startedAt = generation; }
        List<StorySummaryResponse> stories = List.copyOf(load.get());
        synchronized (entries) {
            if (startedAt == generation) entries.put(language, new Entry(stories, clock.millis() + TTL_MS));
        }
        return stories;
    }
    private Entry entry(Language language) {
        synchronized (entries) { return entries.get(language); }
    }
    private boolean isFresh(Entry entry) {
        return entry != null && entry.expiresAt() > clock.millis();
    }
    private boolean acquire(ReentrantLock lock) {
        try {
            return lock.tryLock(waitMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
