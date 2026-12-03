package com.buyology.ecommerce.infrastructure.catalogue;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The catalogue version: a number every replica agrees on, bumped after any change to what the
 * catalogue endpoints return.
 *
 * <p>Writers call {@link #bumpAfterCommit}. Nothing is bumped until the transaction commits, so a
 * rolled-back edit costs nothing and no replica reloads before the new rows are visible. Bumps are
 * coalesced: one transaction is one bump however many rows it wrote, and the store sees at most one
 * bump per {@link CatalogueCacheSettings#minBumpInterval()}, so a bulk import or a burst of orders
 * is one invalidation rather than thousands.
 *
 * <p>Each replica reads the shared version every {@link CatalogueCacheSettings#pollInterval()}. That
 * one round trip is the whole cross-replica protocol: a bump written by one replica is seen by the
 * other within a poll, and nothing can be missed, because the poll compares values rather than
 * waiting for messages. All state changes happen on the single scheduler thread.
 *
 * <p>When the store cannot be reached the replica stops trusting what it last read
 * ({@link #isTrusted()} turns false after {@link CatalogueCacheSettings#trustWindow()}). Its own
 * changes then bump a local epoch, which still invalidates its own cache, and the shared bump is kept
 * owed and written when the store answers again. Nothing here ever throws to a caller.
 */
public class CatalogueVersionService implements CatalogueVersionView, ApplicationEventPublisherAware, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(CatalogueVersionService.class);
    private static final long FAILURE_LOG_INTERVAL_MILLIS = 60_000;

    private final CatalogueVersionStore store;
    private final CatalogueCacheSettings settings;
    private final Clock clock;
    private final ScheduledExecutorService scheduler;
    private final List<Consumer<Snapshot>> listeners = new CopyOnWriteArrayList<>();
    private volatile ApplicationEventPublisher publisher;

    private volatile Snapshot snapshot;
    private volatile long lastSuccessMillis = Long.MIN_VALUE / 2;
    private final Object bumpLock = new Object();
    /** A change is waiting to be bumped. Guarded by bumpLock, as are the next four. */
    private boolean bumpPending;
    /** When the booked flush runs; MAX_VALUE when none is booked. */
    private long flushAt = Long.MAX_VALUE;
    /** Identifies the booked flush; a superseded one finds it changed and does nothing. */
    private long flushTicket;
    private long lastBumpMillis = Long.MIN_VALUE / 2;
    private String pendingReason = "";
    /** A bump the store has not accepted yet, retried on every successful poll. */
    private volatile boolean bumpOwed;
    private volatile long lastFailureLogMillis = Long.MIN_VALUE / 2;

    public CatalogueVersionService(CatalogueVersionStore store, CatalogueCacheSettings settings, Clock clock,
                                   ScheduledExecutorService scheduler) {
        this.store = store;
        this.settings = settings;
        this.clock = clock;
        this.scheduler = scheduler;
        this.snapshot = new Snapshot(0, clock.instant(), 0, 0);
    }

    /** Starts polling. The first read runs at once, so the version is usually known before traffic. */
    public void start() {
        long every = settings.pollInterval().toMillis();
        scheduler.scheduleWithFixedDelay(this::pollQuietly, 0, every, TimeUnit.MILLISECONDS);
    }

    @Override
    public void destroy() {
        scheduler.shutdownNow();
    }

    @Override
    public void setApplicationEventPublisher(ApplicationEventPublisher publisher) {
        this.publisher = publisher;
    }

    @Override
    public Snapshot snapshot() {
        return snapshot;
    }

    @Override
    public boolean isTrusted() {
        return clock.millis() - lastSuccessMillis <= settings.trustWindow().toMillis();
    }

    /** Called on this replica after it sees the version change, its own bumps included. */
    public void addListener(Consumer<Snapshot> listener) {
        listeners.add(listener);
    }

    // ── Bumping ──────────────────────────────────────────────────────────────

    /**
     * Bumps the version once the current transaction commits, or soon if there is no transaction.
     *
     * <p>Registered once per transaction however often it is called. {@code afterCompletion} rather
     * than {@code afterCommit}: a write made inside another synchronisation's afterCommit callback can
     * still register here and be heard, which an afterCommit registered that late would not be.
     *
     * @param stockOnly true when the write only moved stock counts; such a bump may wait
     *                  {@link CatalogueCacheSettings#stockBumpDelay()}. One other write in the same
     *                  transaction makes the whole transaction an ordinary change.
     */
    public void bumpAfterCommit(String reason, boolean stockOnly) {
        try {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                for (TransactionSynchronization existing : TransactionSynchronizationManager.getSynchronizations()) {
                    if (existing instanceof BumpOnCommit bump && bump.owner == this) {
                        bump.add(reason, stockOnly);
                        return;
                    }
                }
                TransactionSynchronizationManager.registerSynchronization(new BumpOnCommit(this, reason, stockOnly));
                return;
            }
        } catch (RuntimeException registrationFailed) {
            // Synchronisation in an unusual state (being torn down). Bumping a little early is safe;
            // missing a change is not.
            log.debug("Could not register a catalogue bump with the transaction: {}", registrationFailed.toString());
        }
        requestBump(reason, stockOnly);
    }

    /** As {@link #bumpAfterCommit(String, boolean)} for an ordinary change. */
    public void bumpAfterCommit(String reason) {
        bumpAfterCommit(reason, false);
    }

    /** Bumps soon, coalesced with any other bump requested meanwhile. */
    public void requestBump(String reason) {
        requestBump(reason, false);
    }

    /**
     * Bumps at the earliest moment any pending request allows: {@code bumpCoalesce} after an ordinary
     * change, {@code stockBumpDelay} after a stock-only one, and never sooner than
     * {@code minBumpInterval} after the last bump. An ordinary change while a stock bump waits brings
     * the bump forward; nothing ever pushes one back.
     */
    public void requestBump(String reason, boolean stockOnly) {
        long now = clock.millis();
        long wait = (stockOnly ? settings.stockBumpDelay() : settings.bumpCoalesce()).toMillis();
        long ticket;
        long delay;
        synchronized (bumpLock) {
            if (!stockOnly || !bumpPending) pendingReason = reason;
            bumpPending = true;
            long target = Math.max(now + wait, lastBumpMillis + settings.minBumpInterval().toMillis());
            if (target >= flushAt) return; // an earlier flush is already booked and will carry this
            flushAt = target;
            ticket = ++flushTicket;
            delay = Math.max(0, target - now);
        }
        try {
            scheduler.schedule(() -> flushBooked(ticket), delay, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException shuttingDown) {
            synchronized (bumpLock) {
                if (flushTicket == ticket) flushAt = Long.MAX_VALUE;
            }
        }
    }

    /**
     * Bumps now and waits briefly for it, for a starting replica: a deploy can change what the
     * catalogue returns (a migration, a new field), and the replica still running the old code has to
     * hear of it.
     */
    public void bumpNow(String reason) {
        try {
            scheduler.submit(() -> {
                synchronized (bumpLock) {
                    pendingReason = reason;
                    bumpPending = true;
                    ++flushTicket; // whatever was booked is carried by this one
                    flushAt = Long.MAX_VALUE;
                }
                flushQuietly();
            }).get(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("Catalogue version bump ({}) did not finish: {}", reason, e.toString());
        }
    }

    /** Runs a booked flush, unless a later booking or an earlier flush has taken its place. */
    private void flushBooked(long ticket) {
        synchronized (bumpLock) {
            if (ticket != flushTicket) return;
            flushAt = Long.MAX_VALUE;
        }
        flushQuietly();
    }

    private void flushQuietly() {
        try {
            flush();
        } catch (RuntimeException unexpected) {
            log.warn("Catalogue version bump failed unexpectedly: {}", unexpected.toString());
        }
    }

    /** Writes the pending bump, if there is one. Runs on the scheduler thread. */
    void flush() {
        long now = clock.millis();
        String reason;
        synchronized (bumpLock) {
            if (!bumpPending && !bumpOwed) return;
            bumpPending = false;
            lastBumpMillis = now;
            reason = pendingReason;
        }
        long version;
        try {
            version = store.bump(now);
        } catch (RuntimeException storeDown) {
            bumpOwed = true;
            storeFailed("bump", storeDown);
            bumpLocally();
            return;
        }
        bumpOwed = false;
        lastSuccessMillis = clock.millis();
        log.debug("Catalogue version {} ({})", version, reason);
        apply(version, Instant.ofEpochMilli(now), snapshot.imageEpoch());
    }

    /** Invalidates this replica's own cache when the others cannot be told. */
    private void bumpLocally() {
        Snapshot before = snapshot;
        Snapshot after = new Snapshot(before.version(), before.changedAt(), before.localEpoch() + 1,
                before.imageEpoch());
        changed(after, true);
    }

    // ── Polling ──────────────────────────────────────────────────────────────

    private void pollQuietly() {
        try {
            poll();
        } catch (RuntimeException unexpected) {
            log.warn("Catalogue version poll failed unexpectedly: {}", unexpected.toString());
        }
    }

    /** Reads the shared version and applies it. Runs on the scheduler thread. */
    void poll() {
        CatalogueVersionStore.State state;
        try {
            state = store.read();
        } catch (RuntimeException storeDown) {
            storeFailed("read", storeDown);
            return;
        }
        lastSuccessMillis = clock.millis();
        apply(state.version(), Instant.ofEpochMilli(state.changedAtMillis()), state.imageEpoch());
        if (bumpOwed) {
            flush();
        }
    }

    private void apply(long version, Instant changedAt, long imageEpoch) {
        Snapshot before = snapshot;
        if (before.version() == version && before.imageEpoch() == imageEpoch
                && before.changedAt().equals(changedAt)) {
            return;
        }
        Snapshot after = new Snapshot(version, changedAt, before.localEpoch(), imageEpoch);
        // The first read after start-up is learning the version, not a change: nothing is cached
        // against it yet.
        changed(after, before.version() != version && before.version() != 0);
    }

    private void changed(Snapshot after, boolean versionChanged) {
        if (versionChanged) {
            // Memos first, so the reloads the new snapshot sets off read fresh values.
            ApplicationEventPublisher events = publisher;
            if (events != null) {
                try {
                    events.publishEvent(new CatalogueChangedEvent(after.version()));
                } catch (RuntimeException listenerFailed) {
                    log.warn("A catalogue change listener failed: {}", listenerFailed.toString());
                }
            }
        }
        snapshot = after;
        if (versionChanged) {
            for (Consumer<Snapshot> listener : listeners) {
                try {
                    listener.accept(after);
                } catch (RuntimeException listenerFailed) {
                    log.warn("A catalogue version listener failed: {}", listenerFailed.toString());
                }
            }
        }
    }

    private void storeFailed(String what, RuntimeException e) {
        long now = clock.millis();
        if (now - lastFailureLogMillis >= FAILURE_LOG_INTERVAL_MILLIS) {
            lastFailureLogMillis = now;
            log.warn("Catalogue version {} failed; the catalogue cache falls back to its flat TTL until "
                    + "Redis answers: {}", what, e.toString());
        }
    }

    /** One per transaction; bumps only if it committed. */
    private static final class BumpOnCommit implements TransactionSynchronization {
        private final CatalogueVersionService owner;
        private String reason;
        private boolean stockOnly;

        BumpOnCommit(CatalogueVersionService owner, String reason, boolean stockOnly) {
            this.owner = owner;
            this.reason = reason;
            this.stockOnly = stockOnly;
        }

        /** Another write in the same transaction. A transaction's synchronisations are its own thread's. */
        void add(String reason, boolean stockOnly) {
            if (this.stockOnly && !stockOnly) {
                this.stockOnly = false;
                this.reason = reason;
            }
        }

        @Override
        public void afterCompletion(int status) {
            if (status == STATUS_COMMITTED) {
                owner.requestBump(reason, stockOnly);
            }
        }
    }
}
