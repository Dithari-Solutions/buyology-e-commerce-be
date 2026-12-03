package com.buyology.ecommerce.infrastructure.catalogue;

import java.util.List;
import java.util.Map;

/**
 * The shared ranking of catalogue request keys, and which replicas are serving.
 *
 * <p>Shared so that a replica starting after a deploy knows what visitors ask for most, which it
 * cannot learn from its own empty cache. Every method may throw; callers fall back to local knowledge.
 */
public interface CatalogueHotKeys {

    /** Adds request counts to the ranking. */
    void add(Map<String, Long> hits, long nowMillis);

    /** The most requested keys over roughly the last one to two hours, most requested first. */
    List<String> top(int limit, long nowMillis);

    /** Records that this replica is serving traffic. */
    void heartbeat(String instanceId, long nowMillis);

    /** Whether a replica other than this one has reported serving since {@code sinceMillis}. */
    boolean otherReplicaServing(String instanceId, long sinceMillis);

    /** Removes this replica from the serving set, on shutdown. */
    void leave(String instanceId);
}
