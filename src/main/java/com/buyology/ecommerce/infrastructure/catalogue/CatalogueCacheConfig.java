package com.buyology.ecommerce.infrastructure.catalogue;

import org.hibernate.cfg.AvailableSettings;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/**
 * Wires the long-lived catalogue cache: the shared version, the write detector that bumps it, and the
 * background refresher. {@code CatalogueCacheFilter} picks these up when present and runs on its old
 * flat TTL when they are not.
 *
 * <p>Every number has a production default in {@link CatalogueCacheSettings#defaults()}; the
 * {@code app.catalogue-cache.*} properties exist to change one without a code change in an emergency
 * and are not set anywhere.
 */
@Configuration(proxyBeanMethods = false)
public class CatalogueCacheConfig {

    /** Plain numbers rather than Duration strings, so binding needs no Boot-specific converter. */
    @Bean
    public CatalogueCacheSettings catalogueCacheSettings(
            @Value("${app.catalogue-cache.soft-ttl-seconds:600}") long softTtlSeconds,
            @Value("${app.catalogue-cache.hard-ttl-seconds:1800}") long hardTtlSeconds,
            @Value("${app.catalogue-cache.max-entries:1024}") int maxEntries,
            @Value("${app.catalogue-cache.max-total-bytes:67108864}") long maxTotalBytes,
            @Value("${app.catalogue-cache.stock-bump-delay-seconds:15}") long stockBumpDelaySeconds,
            @Value("${app.catalogue-cache.refresh-threads:3}") int refreshThreads,
            @Value("${app.catalogue-cache.refresh-ahead-keys:48}") int refreshAheadKeys,
            @Value("${app.catalogue-cache.warmup-keys:48}") int warmupKeys,
            @Value("${app.catalogue-cache.warmup-hold-seconds:45}") long warmupHoldSeconds) {
        CatalogueCacheSettings d = CatalogueCacheSettings.defaults();
        Duration hardTtl = Duration.ofSeconds(Math.max(60, hardTtlSeconds));
        // The hard cap is the promise: nothing older is ever served. A soft TTL above it would be
        // meaningless, so it is clamped rather than trusted.
        Duration softTtl = Duration.ofSeconds(Math.max(1, Math.min(softTtlSeconds, hardTtl.toSeconds())));
        return new CatalogueCacheSettings(softTtl, hardTtl, d.degradedTtl(), Math.max(16, maxEntries),
                Math.max(1L << 20, maxTotalBytes), d.maxBodyBytes(), d.loadWait(), d.changeWait(),
                d.pollInterval(), d.bumpCoalesce(), Duration.ofSeconds(Math.max(0, stockBumpDelaySeconds)),
                d.minBumpInterval(), d.trustWindow(), Math.max(1, refreshThreads), d.refreshQueue(),
                d.refreshTimeout(), Math.max(0, refreshAheadKeys), d.refreshAheadDelay(), Math.max(0, warmupKeys),
                Duration.ofSeconds(Math.max(0, warmupHoldSeconds)), d.hotKeyFlush(), d.hotKeyMax());
    }

    @Bean
    public CatalogueVersionService catalogueVersionService(StringRedisTemplate redis, CatalogueCacheSettings settings) {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "catalogue-version");
            thread.setDaemon(true);
            return thread;
        });
        CatalogueVersionService service = new CatalogueVersionService(
                new RedisCatalogueVersionStore(redis), settings, Clock.systemUTC(), scheduler);
        service.start();
        return service;
    }

    /**
     * Registered with Hibernate as its statement inspector, so every write to a catalogue table, entity
     * save or bulk query alike, bumps the version after its transaction commits.
     */
    @Bean
    public HibernatePropertiesCustomizer catalogueChangeDetection(CatalogueVersionService versions) {
        CatalogueChangeDetector detector = new CatalogueChangeDetector(versions::bumpAfterCommit);
        return properties -> properties.put(AvailableSettings.STATEMENT_INSPECTOR, detector);
    }

    @Bean
    public CatalogueRefreshAuth catalogueRefreshAuth() {
        return new CatalogueRefreshAuth();
    }

    @Bean
    public CatalogueRefresher catalogueRefresher(CatalogueCacheSettings settings, CatalogueRefreshAuth auth,
                                                 StringRedisTemplate redis, CatalogueVersionService versions) {
        CatalogueRefresher refresher = new CatalogueRefresher(settings, auth,
                new RedisCatalogueHotKeys(redis, settings.hotKeyMax()), Clock.systemUTC(),
                CatalogueRefresher.loopback(), () -> versions.bumpNow("replica started"));
        versions.addListener(snapshot -> refresher.onVersionChanged());
        refresher.start();
        return refresher;
    }

    @Bean
    public CatalogueWarmupHealthIndicator catalogueWarmupHealthIndicator(CatalogueRefresher refresher) {
        return new CatalogueWarmupHealthIndicator(refresher);
    }
}
