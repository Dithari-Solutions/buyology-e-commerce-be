package com.buyology.ecommerce.infrastructure.catalogue;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@link CatalogueHotKeys} in Redis sorted sets.
 *
 * <p>Counts go into one set per clock hour ({@code catalogue:hot:<hour>}, kept three hours) and the
 * ranking is read from the current and previous hour together. That forgets yesterday's favourites
 * without any decay arithmetic. Each set is trimmed to the {@code maxKeys} most requested, so junk
 * query strings cannot grow it: a key has to out-request the real pages to stay.
 *
 * <p>Serving replicas are members of {@code catalogue:replicas}, scored by their last heartbeat.
 */
public class RedisCatalogueHotKeys implements CatalogueHotKeys {

    static final String HOT_PREFIX = "catalogue:hot:";
    static final String REPLICAS_KEY = "catalogue:replicas";
    private static final long HOUR_MILLIS = 3_600_000L;
    private static final Duration HOT_RETENTION = Duration.ofHours(3);

    private final StringRedisTemplate redis;
    private final int maxKeys;

    public RedisCatalogueHotKeys(StringRedisTemplate redis, int maxKeys) {
        this.redis = redis;
        this.maxKeys = maxKeys;
    }

    static String bucket(long nowMillis) {
        return HOT_PREFIX + (nowMillis / HOUR_MILLIS);
    }

    @Override
    public void add(Map<String, Long> hits, long nowMillis) {
        if (hits.isEmpty()) return;
        String key = bucket(nowMillis);
        ZSetOperations<String, String> zset = redis.opsForZSet();
        for (Map.Entry<String, Long> hit : hits.entrySet()) {
            zset.incrementScore(key, hit.getKey(), hit.getValue());
        }
        redis.expire(key, HOT_RETENTION);
        zset.removeRange(key, 0, -(maxKeys + 1L));
    }

    @Override
    public List<String> top(int limit, long nowMillis) {
        Map<String, Double> merged = new HashMap<>();
        ZSetOperations<String, String> zset = redis.opsForZSet();
        for (String key : List.of(bucket(nowMillis), bucket(nowMillis - HOUR_MILLIS))) {
            Set<ZSetOperations.TypedTuple<String>> ranked = zset.reverseRangeWithScores(key, 0, limit * 2L - 1);
            if (ranked == null) continue;
            for (ZSetOperations.TypedTuple<String> tuple : ranked) {
                if (tuple.getValue() == null) continue;
                merged.merge(tuple.getValue(), tuple.getScore() == null ? 0 : tuple.getScore(), Double::sum);
            }
        }
        List<Map.Entry<String, Double>> sorted = new ArrayList<>(merged.entrySet());
        sorted.sort(Map.Entry.<String, Double>comparingByValue().reversed());
        return sorted.stream().limit(limit).map(Map.Entry::getKey).toList();
    }

    @Override
    public void heartbeat(String instanceId, long nowMillis) {
        ZSetOperations<String, String> zset = redis.opsForZSet();
        zset.add(REPLICAS_KEY, instanceId, nowMillis);
        zset.removeRangeByScore(REPLICAS_KEY, 0, nowMillis - Duration.ofMinutes(10).toMillis());
        redis.expire(REPLICAS_KEY, Duration.ofDays(1));
    }

    @Override
    public boolean otherReplicaServing(String instanceId, long sinceMillis) {
        Set<String> live = redis.opsForZSet().rangeByScore(REPLICAS_KEY, sinceMillis, Double.MAX_VALUE);
        return live != null && live.stream().anyMatch(member -> !member.equals(instanceId));
    }

    @Override
    public void leave(String instanceId) {
        redis.opsForZSet().remove(REPLICAS_KEY, instanceId);
    }
}
