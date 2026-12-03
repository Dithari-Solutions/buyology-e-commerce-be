package com.buyology.ecommerce.infrastructure.catalogue;

import java.util.List;

/** What the background refresher may ask the cache. Implemented by CatalogueCacheFilter. */
public interface CatalogueCacheView {

    /** True when the key has no entry, or one that is stale, expired or past a price change. */
    boolean needsReload(String key);

    /** True when the cache holds an entry for the key, servable or not. */
    boolean holds(String key);

    /** This replica's most recently served keys, for when the shared ranking is unavailable. */
    List<String> recentKeys(int limit);

    CatalogueCacheView EMPTY = new CatalogueCacheView() {
        @Override
        public boolean needsReload(String key) {
            return true;
        }

        @Override
        public boolean holds(String key) {
            return false;
        }

        @Override
        public List<String> recentKeys(int limit) {
            return List.of();
        }
    };
}
