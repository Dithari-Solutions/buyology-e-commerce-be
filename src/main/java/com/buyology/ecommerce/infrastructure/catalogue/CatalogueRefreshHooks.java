package com.buyology.ecommerce.infrastructure.catalogue;

import jakarta.servlet.http.HttpServletRequest;

/**
 * What the catalogue cache asks of the background refresher. Implemented by
 * {@link CatalogueRefresher}; {@link #NONE} keeps the cache working alone, as in unit tests.
 */
public interface CatalogueRefreshHooks {

    /** Whether this request is one of this replica's own background reloads. */
    boolean isInternalRefresh(HttpServletRequest request);

    /** Reloads the key behind the visitor; a reload already queued or running is not repeated. */
    void reloadInBackground(String key);

    /** Reloads the key just after {@code atMillis}, when a price in its body changes. */
    void reloadAt(String key, long atMillis);

    /** Counts a request for the key towards the shared ranking. */
    void recordHit(String key);

    /** Gives the refresher read access to the cache. */
    void attach(CatalogueCacheView cache);

    CatalogueRefreshHooks NONE = new CatalogueRefreshHooks() {
        @Override
        public boolean isInternalRefresh(HttpServletRequest request) {
            return false;
        }

        @Override
        public void reloadInBackground(String key) {
        }

        @Override
        public void reloadAt(String key, long atMillis) {
        }

        @Override
        public void recordHit(String key) {
        }

        @Override
        public void attach(CatalogueCacheView cache) {
        }
    };
}
