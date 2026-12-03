package com.buyology.ecommerce.infrastructure.catalogue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronizationUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The shared catalogue version: bumped only after a commit, once per burst, never lost when Redis
 * is down, and heard from another replica by polling.
 */
class CatalogueVersionServiceTest {

    private static final Duration COALESCE = Duration.ofMillis(50);
    private static final Duration STOCK_DELAY = Duration.ofMillis(600);
    private static final Duration MIN_INTERVAL = Duration.ofMillis(150);

    /** An in-memory store standing in for Redis, which can be made to fail. */
    static final class FakeStore implements CatalogueVersionStore {
        volatile long version = 1_000;
        volatile long changedAt = 0;
        volatile long imageEpoch = 0;
        volatile boolean down;
        final List<Long> bumpTimes = new CopyOnWriteArrayList<>();

        @Override
        public State read() {
            if (down) throw new IllegalStateException("redis down");
            return new State(version, changedAt, imageEpoch);
        }

        @Override
        public synchronized long bump(long nowMillis) {
            if (down) throw new IllegalStateException("redis down");
            bumpTimes.add(System.nanoTime());
            changedAt = nowMillis;
            return ++version;
        }
    }

    private final FakeStore store = new FakeStore();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-04T10:00:00Z"));
    private final CatalogueVersionService service = new CatalogueVersionService(store,
            CatalogueCacheSettings.defaults().withBumpTiming(COALESCE, STOCK_DELAY, MIN_INTERVAL), clock, scheduler);
    private final List<CatalogueVersionView.Snapshot> heard = new CopyOnWriteArrayList<>();
    private final List<Object> events = new CopyOnWriteArrayList<>();

    CatalogueVersionServiceTest() {
        service.addListener(heard::add);
        service.setApplicationEventPublisher(new ApplicationEventPublisher() {
            @Override
            public void publishEvent(Object event) {
                events.add(event);
            }
        });
    }

    @AfterEach
    void stop() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        scheduler.shutdownNow();
    }

    private static void await(BooleanSupplier condition, String what) throws InterruptedException {
        long giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > giveUp) fail("timed out waiting: " + what);
            Thread.sleep(5);
        }
    }

    /** Runs the work of a transaction and then its completion, as a transaction manager would. */
    private void inTransaction(Runnable work, int outcome) {
        TransactionSynchronizationManager.initSynchronization();
        try {
            work.run();
            List<TransactionSynchronization> registered = TransactionSynchronizationManager.getSynchronizations();
            TransactionSynchronizationUtils.invokeAfterCompletion(registered, outcome);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    // ── After commit, once ───────────────────────────────────────────────────

    @Test
    void aTransactionBumpsOnlyAfterItCommitsAndOnlyOnceHoweverManyRowsItWrote() throws Exception {
        service.poll();
        TransactionSynchronizationManager.initSynchronization();
        for (int i = 0; i < 25; i++) service.bumpAfterCommit("write to products");
        assertEquals(1, TransactionSynchronizationManager.getSynchronizations().size(), "one registration per transaction");
        Thread.sleep(COALESCE.toMillis() * 4);
        assertTrue(store.bumpTimes.isEmpty(), "nothing may be announced before the rows are visible");

        TransactionSynchronizationUtils.invokeAfterCompletion(
                TransactionSynchronizationManager.getSynchronizations(), TransactionSynchronization.STATUS_COMMITTED);
        TransactionSynchronizationManager.clearSynchronization();

        await(() -> store.bumpTimes.size() == 1, "the bump");
        Thread.sleep(MIN_INTERVAL.toMillis() * 2);
        assertEquals(1, store.bumpTimes.size());
        assertEquals(1_001, service.snapshot().version());
    }

    @Test
    void aRolledBackTransactionBumpsNothing() throws Exception {
        inTransaction(() -> service.bumpAfterCommit("write to products"), TransactionSynchronization.STATUS_ROLLED_BACK);
        Thread.sleep(COALESCE.toMillis() * 4);
        assertTrue(store.bumpTimes.isEmpty());
    }

    @Test
    void aWriteOutsideATransactionStillBumps() throws Exception {
        service.bumpAfterCommit("write to products");
        await(() -> store.bumpTimes.size() == 1, "the bump");
    }

    // ── Bursts ───────────────────────────────────────────────────────────────

    @Test
    void aBurstOfCommitsIsOneBump() throws Exception {
        for (int i = 0; i < 200; i++) {
            inTransaction(() -> service.bumpAfterCommit("write to store_products"), TransactionSynchronization.STATUS_COMMITTED);
        }
        await(() -> store.bumpTimes.size() == 1, "the bump");
        Thread.sleep(MIN_INTERVAL.toMillis() * 2);
        assertEquals(1, store.bumpTimes.size(), "an import of two hundred rows is one invalidation");
    }

    @Test
    void bumpsAreNeverCloserThanTheMinimumInterval() throws Exception {
        service.requestBump("first");
        await(() -> store.bumpTimes.size() == 1, "the first bump");
        service.requestBump("second");
        await(() -> store.bumpTimes.size() == 2, "the second bump");
        long gapMillis = TimeUnit.NANOSECONDS.toMillis(store.bumpTimes.get(1) - store.bumpTimes.get(0));
        assertTrue(gapMillis >= MIN_INTERVAL.toMillis() - 20, "gap was " + gapMillis + "ms");
    }

    @Test
    void aStockOnlyChangeWaitsLongerSoARunOfOrdersIsOneBump() throws Exception {
        long began = System.nanoTime();
        for (int i = 0; i < 10; i++) {
            inTransaction(() -> service.bumpAfterCommit("stock in store_products", true), TransactionSynchronization.STATUS_COMMITTED);
            Thread.sleep(20);
        }
        Thread.sleep(COALESCE.toMillis() * 3);
        assertTrue(store.bumpTimes.isEmpty(), "a stock count may wait for the stock delay");
        await(() -> store.bumpTimes.size() == 1, "the stock bump");
        long waited = TimeUnit.NANOSECONDS.toMillis(store.bumpTimes.get(0) - began);
        assertTrue(waited >= STOCK_DELAY.toMillis() - 20, "bumped after " + waited + "ms");
        Thread.sleep(STOCK_DELAY.toMillis());
        assertEquals(1, store.bumpTimes.size());
    }

    @Test
    void anOrdinaryChangeBringsAWaitingStockBumpForward() throws Exception {
        service.requestBump("stock in products", true);
        Thread.sleep(COALESCE.toMillis());
        long began = System.nanoTime();
        service.requestBump("write to product_translations");
        await(() -> store.bumpTimes.size() == 1, "the bump");
        long waited = TimeUnit.NANOSECONDS.toMillis(store.bumpTimes.get(0) - began);
        assertTrue(waited < STOCK_DELAY.toMillis() / 2, "an edit must not wait for the stock delay: " + waited + "ms");
        Thread.sleep(STOCK_DELAY.toMillis() + 100);
        assertEquals(1, store.bumpTimes.size(), "the superseded stock flush must find nothing left to do");
    }

    @Test
    void aTransactionWithAnyOrdinaryWriteIsAnOrdinaryChange() throws Exception {
        long began = System.nanoTime();
        inTransaction(() -> {
            service.bumpAfterCommit("stock in store_products", true);
            service.bumpAfterCommit("write to store_products", false);
        }, TransactionSynchronization.STATUS_COMMITTED);
        await(() -> store.bumpTimes.size() == 1, "the bump");
        assertTrue(TimeUnit.NANOSECONDS.toMillis(store.bumpTimes.get(0) - began) < STOCK_DELAY.toMillis() / 2);
    }

    // ── Hearing other replicas ───────────────────────────────────────────────

    @Test
    void aPollHearsAnotherReplicasBumpAndTellsListeners() {
        service.poll();
        assertEquals(1_000, service.snapshot().version());
        assertTrue(heard.isEmpty(), "learning the version at start-up is not a change");
        assertTrue(service.isTrusted());

        store.version = 1_005;
        store.changedAt = Instant.parse("2026-12-04T10:00:01Z").toEpochMilli();
        service.poll();

        assertEquals(1_005, service.snapshot().version());
        assertEquals(Instant.parse("2026-12-04T10:00:01Z"), service.snapshot().changedAt());
        assertEquals(1, heard.size());
        assertEquals(List.of(new CatalogueChangedEvent(1_005)), events);
    }

    @Test
    void anImageReplacementElsewhereMovesTheImageEpochWithoutACatalogueChange() {
        service.poll();
        store.imageEpoch = 7;
        service.poll();
        assertEquals(7, service.snapshot().imageEpoch());
        assertTrue(heard.isEmpty());
    }

    // ── Redis down ───────────────────────────────────────────────────────────

    @Test
    void withRedisDownAChangeStillInvalidatesThisReplicaAndIsAnnouncedWhenRedisReturns() throws Exception {
        service.poll();
        store.down = true;
        service.requestBump("write to products");
        await(() -> service.snapshot().localEpoch() == 1, "the local bump");
        assertEquals(1, heard.size(), "this replica's own cache must hear it");
        assertTrue(store.bumpTimes.isEmpty());

        clock.advance(Duration.ofSeconds(11));
        service.poll();
        assertFalse(service.isTrusted(), "past the trust window the cache falls back to its flat TTL");

        store.down = false;
        service.poll();
        assertTrue(service.isTrusted());
        assertEquals(1, store.bumpTimes.size(), "the owed bump is written as soon as Redis answers");
        assertEquals(1_001, service.snapshot().version());
    }

    @Test
    void nothingThrowsToTheCallerWhenRedisIsDown() {
        store.down = true;
        assertDoesNotThrow(service::poll);
        assertDoesNotThrow(() -> service.bumpAfterCommit("write to products"));
        assertDoesNotThrow(() -> service.bumpNow("replica started"));
        assertFalse(service.isTrusted());
    }

    @Test
    void bumpNowIsWrittenBeforeItReturns() {
        service.poll();
        service.bumpNow("replica started");
        assertEquals(1, store.bumpTimes.size());
        assertEquals(1_001, service.snapshot().version());
        assertEquals(1, heard.size());
    }

    @Test
    void aFailingListenerDoesNotStopTheOthers() {
        AtomicInteger after = new AtomicInteger();
        service.addListener(s -> { throw new IllegalStateException("boom"); });
        service.addListener(s -> after.incrementAndGet());
        service.poll();
        store.version = 2_000;
        assertDoesNotThrow(service::poll);
        assertEquals(1, after.get());
    }
}
