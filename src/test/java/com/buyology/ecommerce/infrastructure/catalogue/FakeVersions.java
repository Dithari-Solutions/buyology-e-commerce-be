package com.buyology.ecommerce.infrastructure.catalogue;

import java.time.Instant;

/** A catalogue version the test sets directly. Trusted until told otherwise. */
public final class FakeVersions implements CatalogueVersionView {

    private volatile Snapshot snapshot;
    private volatile boolean trusted = true;

    public FakeVersions(long version) {
        this.snapshot = new Snapshot(version, Instant.EPOCH, 0, 0);
    }

    public void bump() {
        snapshot = new Snapshot(snapshot.version() + 1, Instant.now(), snapshot.localEpoch(), snapshot.imageEpoch());
    }

    public void bumpLocally() {
        snapshot = new Snapshot(snapshot.version(), snapshot.changedAt(), snapshot.localEpoch() + 1, snapshot.imageEpoch());
    }

    public void trusted(boolean trusted) {
        this.trusted = trusted;
    }

    @Override
    public Snapshot snapshot() {
        return snapshot;
    }

    @Override
    public boolean isTrusted() {
        return trusted;
    }
}
