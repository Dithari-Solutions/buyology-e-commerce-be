package com.buyology.ecommerce.story.service;

import com.buyology.ecommerce.common.enums.Language;
import com.buyology.ecommerce.story.dto.StorySummaryResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class StoryFeedCacheTest {
    private static final long WAIT_MS = 100;
    private static final long START = Instant.parse("2026-10-07T12:00:00Z").toEpochMilli();
    private static final List<StorySummaryResponse> OLD = feed("old"), NEW = feed("new");
    private final Clock clock = mock(Clock.class);
    private final StoryFeedCache cache = new StoryFeedCache(clock, WAIT_MS);
    private final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    private final ExecutorService executor = Executors.newCachedThreadPool();

    private static List<StorySummaryResponse> feed(String title) {
        return List.of(new StorySummaryResponse(UUID.randomUUID(), title, null, "ACTIVE", List.of(), 0, 0, false, 0));
    }
    /** A load that holds its lock until the test lets go, as a read that never returns would. */
    private Future<List<StorySummaryResponse>> stuckLoad(List<StorySummaryResponse> result) throws Exception {
        Future<List<StorySummaryResponse>> load = executor.submit(() -> cache.get(Language.EN, () -> {
            entered.countDown();
            try { assertTrue(release.await(5, TimeUnit.SECONDS)); } catch (InterruptedException e) { throw new RuntimeException(e); }
            return result;
        }));
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        return load;
    }
    private static List<StorySummaryResponse> mustNotLoad() { throw new AssertionError("should have used the snapshot"); }
    @AfterEach void finish() { release.countDown(); executor.shutdownNow(); }
    @BeforeEach void start() { when(clock.millis()).thenReturn(START); }

    @Test void aReaderTakesTheExpiredSnapshotRatherThanWaitOutAStuckLoad() throws Exception {
        cache.get(Language.EN, () -> OLD);
        when(clock.millis()).thenReturn(START + 60_001);
        Future<List<StorySummaryResponse>> load = stuckLoad(NEW);
        long began = System.nanoTime();
        assertEquals(OLD, cache.get(Language.EN, StoryFeedCacheTest::mustNotLoad));
        long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - began);
        assertFalse(load.isDone(), "the load must still be stuck, or nothing was proved");
        assertTrue(waited >= WAIT_MS - 10 && waited < 2_000, "waited " + waited + "ms");
        release.countDown();
        assertEquals(NEW, load.get(5, TimeUnit.SECONDS));
        assertEquals(NEW, cache.get(Language.EN, StoryFeedCacheTest::mustNotLoad));
    }
    @Test void aFreshSnapshotIsServedWithoutTouchingTheLock() throws Exception {
        cache.get(Language.EN, () -> OLD);
        when(clock.millis()).thenReturn(START + 60_001);
        Future<List<StorySummaryResponse>> load = stuckLoad(NEW);
        cache.get(Language.AZ, () -> OLD); // another language has its own lock
        assertEquals(OLD, cache.get(Language.AZ, StoryFeedCacheTest::mustNotLoad));
        assertFalse(load.isDone());
    }
    @Test void withNoSnapshotAReaderLoadsForItselfPastTheWaitAndStoresTheResult() throws Exception {
        Future<List<StorySummaryResponse>> load = stuckLoad(OLD);
        assertEquals(NEW, cache.get(Language.EN, () -> NEW));
        assertFalse(load.isDone());
        assertEquals(NEW, cache.get(Language.EN, StoryFeedCacheTest::mustNotLoad));
    }
    @Test void invalidationNeverWaitsForAStuckLoadAndThatLoadCannotStoreWhatItRead() throws Exception {
        Future<List<StorySummaryResponse>> preEdit = stuckLoad(OLD);
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(2), cache::invalidate);
        release.countDown();
        assertEquals(OLD, preEdit.get(5, TimeUnit.SECONDS), "its own caller still gets an answer");
        assertEquals(NEW, cache.get(Language.EN, () -> NEW), "pre-edit data must not have been stored");
    }
    @Test void anInvalidatedSnapshotIsNeverServedAsStale() throws Exception {
        cache.get(Language.EN, () -> OLD);
        cache.invalidate();
        stuckLoad(NEW);
        assertEquals(NEW, cache.get(Language.EN, () -> NEW));
    }
    @Test void aSnapshotOlderThanItsMediaLinksIsNotServed() throws Exception {
        cache.get(Language.EN, () -> OLD);
        when(clock.millis()).thenReturn(START + 60_000 + 3_600_000);
        stuckLoad(NEW);
        assertEquals(NEW, cache.get(Language.EN, () -> NEW));
    }
    @Test void aFailedLoadStillReachesItsCallerAndLeavesTheSnapshotAlone() {
        cache.get(Language.EN, () -> OLD);
        when(clock.millis()).thenReturn(START + 60_001);
        assertThrows(IllegalStateException.class, () -> cache.get(Language.EN, () -> { throw new IllegalStateException(); }));
        assertEquals(NEW, cache.get(Language.EN, () -> NEW), "the lock must be free for the next reader");
    }
    @Test void anInterruptedReaderStopsWaitingAndKeepsItsInterrupt() throws Exception {
        cache.get(Language.EN, () -> OLD);
        when(clock.millis()).thenReturn(START + 60_001);
        stuckLoad(NEW);
        Thread.currentThread().interrupt();
        try {
            assertEquals(OLD, cache.get(Language.EN, StoryFeedCacheTest::mustNotLoad));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally { Thread.interrupted(); }
    }
    @Test void expiresAndInvalidatesLanguageSnapshots() {
        Clock clock = mock(Clock.class);
        long now = Instant.parse("2026-10-07T12:00:00Z").toEpochMilli();
        when(clock.millis()).thenReturn(now);
        StoryFeedCache cache = new StoryFeedCache(clock);
        AtomicInteger calls = new AtomicInteger();
        java.util.function.Supplier<List<com.buyology.ecommerce.story.dto.StorySummaryResponse>> load = () -> { calls.incrementAndGet(); return List.of(); };
        cache.get(Language.EN, load); cache.get(Language.EN, load);
        assertEquals(1, calls.get());
        cache.get(Language.AZ, load); assertEquals(2, calls.get());
        when(clock.millis()).thenReturn(now + 60_001);
        cache.get(Language.EN, load); assertEquals(3, calls.get());
        cache.invalidate(); cache.get(Language.EN, load); assertEquals(4, calls.get());
    }
    @Test void coalescesConcurrentColdLoadsAndDoesNotCacheFailures() throws Exception {
        StoryFeedCache cache = new StoryFeedCache();
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            java.util.function.Supplier<List<com.buyology.ecommerce.story.dto.StorySummaryResponse>> load = () -> {
                calls.incrementAndGet(); entered.countDown();
                try { assertTrue(release.await(5, TimeUnit.SECONDS)); } catch (InterruptedException e) { throw new RuntimeException(e); }
                return List.of();
            };
            Future<?> first = executor.submit(() -> cache.get(Language.EN, load));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            Future<?> second = executor.submit(() -> cache.get(Language.EN, load));
            release.countDown(); first.get(5, TimeUnit.SECONDS); second.get(5, TimeUnit.SECONDS);
            assertEquals(1, calls.get());
        } finally { executor.shutdownNow(); }
        cache.invalidate();
        assertThrows(IllegalStateException.class, () -> cache.get(Language.EN, () -> { throw new IllegalStateException(); }));
        cache.get(Language.EN, () -> { calls.incrementAndGet(); return List.of(); });
        assertEquals(2, calls.get());
    }
}
