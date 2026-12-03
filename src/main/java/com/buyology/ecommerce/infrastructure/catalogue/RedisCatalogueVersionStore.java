package com.buyology.ecommerce.infrastructure.catalogue;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;

/**
 * The catalogue version in Redis.
 *
 * <ul>
 *   <li>{@value #VERSION_KEY}: the version, a plain counter.</li>
 *   <li>{@value #CHANGED_AT_KEY}: epoch milliseconds of the last bump.</li>
 *   <li>{@value #IMAGE_EPOCH_KEY}: bumped by {@code ContaboObjectService} when a public image is
 *       overwritten or deleted. Read here so one round trip a second carries both.</li>
 * </ul>
 *
 * <p>A missing version starts at the current epoch milliseconds rather than at zero. If Redis loses
 * its data, the counter restarts from a number far above anything it held before, so a version never
 * repeats a value a client has already seen. Clients still compare for inequality, not order.
 */
public class RedisCatalogueVersionStore implements CatalogueVersionStore {

    public static final String VERSION_KEY = "catalogue:version";
    public static final String CHANGED_AT_KEY = "catalogue:changed-at";
    public static final String IMAGE_EPOCH_KEY = "img:rev:epoch";

    /** Increment and stamp in one step, so a reader never sees a new version with an old time. */
    private static final RedisScript<Long> BUMP = new DefaultRedisScript<>(
            "if redis.call('EXISTS', KEYS[1]) == 0 then redis.call('SET', KEYS[1], ARGV[1]) end "
                    + "local v = redis.call('INCR', KEYS[1]) "
                    + "redis.call('SET', KEYS[2], ARGV[1]) "
                    + "return v",
            Long.class);

    private final StringRedisTemplate redis;

    public RedisCatalogueVersionStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public State read() {
        List<String> values = redis.opsForValue().multiGet(List.of(VERSION_KEY, CHANGED_AT_KEY, IMAGE_EPOCH_KEY));
        if (values == null || values.size() != 3) {
            throw new IllegalStateException("Redis returned no catalogue version");
        }
        if (values.get(0) == null) {
            String now = String.valueOf(System.currentTimeMillis());
            redis.opsForValue().setIfAbsent(VERSION_KEY, now);
            redis.opsForValue().setIfAbsent(CHANGED_AT_KEY, now);
            values = redis.opsForValue().multiGet(List.of(VERSION_KEY, CHANGED_AT_KEY, IMAGE_EPOCH_KEY));
            if (values == null || values.size() != 3 || values.get(0) == null) {
                throw new IllegalStateException("Redis did not keep the catalogue version");
            }
        }
        long version = Long.parseLong(values.get(0));
        long changedAt = values.get(1) == null ? 0 : Long.parseLong(values.get(1));
        long imageEpoch = values.get(2) == null ? 0 : Long.parseLong(values.get(2));
        return new State(version, changedAt, imageEpoch);
    }

    @Override
    public long bump(long nowMillis) {
        Long version = redis.execute(BUMP, List.of(VERSION_KEY, CHANGED_AT_KEY), String.valueOf(nowMillis));
        if (version == null) {
            throw new IllegalStateException("Redis did not bump the catalogue version");
        }
        return version;
    }
}
