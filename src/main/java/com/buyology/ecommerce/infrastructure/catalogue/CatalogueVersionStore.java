package com.buyology.ecommerce.infrastructure.catalogue;

/**
 * Where the shared catalogue version lives. Redis in production ({@link RedisCatalogueVersionStore});
 * an interface so the version logic can be tested without one.
 *
 * <p>Every method may throw: a store that cannot be reached is an ordinary condition here, and
 * {@link CatalogueVersionService} is what turns it into the degraded mode.
 */
public interface CatalogueVersionStore {

    /**
     * What the store holds.
     *
     * @param version         the catalogue version
     * @param changedAtMillis when it was last bumped
     * @param imageEpoch      a counter bumped whenever a public image is overwritten or deleted;
     *                        replicas use it to forget the image URLs they hold
     */
    record State(long version, long changedAtMillis, long imageEpoch) {}

    /** The current state, creating the version if the store has none yet. */
    State read();

    /** Increments the version, stamps {@code changedAt}, and returns the new version. */
    long bump(long nowMillis);
}
