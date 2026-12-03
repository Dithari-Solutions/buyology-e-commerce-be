package com.buyology.ecommerce.infrastructure.catalogue;

import java.time.Instant;

/** What a reader of the catalogue version needs: the current value, and whether it can be believed. */
public interface CatalogueVersionView {

    /**
     * The version as this replica knows it.
     *
     * @param version    the shared version; 0 until it has been read once
     * @param changedAt  when the shared version last changed
     * @param localEpoch bumped when this replica changed the catalogue but could not tell the others
     *                   (Redis unreachable). A cache entry is current only if both numbers match.
     * @param imageEpoch the shared image-overwrite counter; see {@code ContaboObjectService}
     */
    record Snapshot(long version, Instant changedAt, long localEpoch, long imageEpoch) {}

    Snapshot snapshot();

    /**
     * Whether the version was read from the shared store recently enough to be relied on. When it is
     * not, another replica may have changed the catalogue without this one hearing of it, and the cache
     * falls back to its old flat TTL.
     */
    boolean isTrusted();

    /** No shared version at all: everything behaves as before versioning. For tests and tools. */
    CatalogueVersionView OFFLINE = new CatalogueVersionView() {
        private final Snapshot none = new Snapshot(0, Instant.EPOCH, 0, 0);

        @Override
        public Snapshot snapshot() {
            return none;
        }

        @Override
        public boolean isTrusted() {
            return false;
        }
    };
}
