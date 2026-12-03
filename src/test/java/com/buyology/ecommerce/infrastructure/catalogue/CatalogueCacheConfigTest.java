package com.buyology.ecommerce.infrastructure.catalogue;

import com.buyology.ecommerce.infrastructure.filter.CatalogueCacheFilter;
import org.hibernate.cfg.AvailableSettings;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** The wiring: what CatalogueCacheConfig builds, and that the filter picks it up. */
class CatalogueCacheConfigTest {

    @SuppressWarnings("unchecked")
    private static StringRedisTemplate redisAt(long version) {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.multiGet(anyList())).thenReturn(Arrays.asList(String.valueOf(version), "1733306400000", null));
        when(redis.opsForZSet()).thenReturn(mock(ZSetOperations.class));
        return redis;
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(CatalogueCacheConfig.class)
            .withBean(StringRedisTemplate.class, () -> redisAt(5))
            .withBean(CatalogueCacheFilter.class);

    @Test
    void theProductionValuesAreTheDefaults() {
        runner.run(context -> assertEquals(CatalogueCacheSettings.defaults(), context.getBean(CatalogueCacheSettings.class)));
    }

    @Test
    void settingsCanBeOverriddenButTheSoftTtlNeverExceedsTheHardCap() {
        runner.withPropertyValues("app.catalogue-cache.soft-ttl-seconds=7200", "app.catalogue-cache.hard-ttl-seconds=900",
                "app.catalogue-cache.warmup-hold-seconds=0").run(context -> {
            CatalogueCacheSettings settings = context.getBean(CatalogueCacheSettings.class);
            assertEquals(900, settings.hardTtl().toSeconds());
            assertEquals(900, settings.softTtl().toSeconds());
            assertTrue(settings.warmupHold().isZero());
        });
    }

    @Test
    void theDetectorIsRegisteredWithHibernate() {
        runner.run(context -> {
            Map<String, Object> properties = new HashMap<>();
            context.getBean(HibernatePropertiesCustomizer.class).customize(properties);
            assertInstanceOf(CatalogueChangeDetector.class, properties.get(AvailableSettings.STATEMENT_INSPECTOR));
        });
    }

    @Test
    void theFilterRunsOnTheSharedVersionOnceItHasBeenRead() {
        runner.run(context -> {
            CatalogueVersionService versions = context.getBean(CatalogueVersionService.class);
            long giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (versions.snapshot().version() != 5) {
                assertTrue(System.nanoTime() < giveUp, "the first poll never landed");
                Thread.sleep(10);
            }
            assertTrue(versions.isTrusted());
            assertEquals(Status.UP, context.getBean(CatalogueWarmupHealthIndicator.class).health().getStatus());

            CatalogueCacheFilter filter = context.getBean(CatalogueCacheFilter.class);
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/brand");
            request.setRequestURI("/api/brand");
            filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
                res.setContentType("application/json");
                res.getWriter().write("{\"data\":[]}");
            });
            MockHttpServletResponse hit = new MockHttpServletResponse();
            filter.doFilter(request, hit, (req, res) -> fail("served from the cache"));
            assertEquals("HIT", hit.getHeader("X-Catalogue-Cache"));
            assertNull(hit.getHeader("Age"), "trusted mode: the version, not the clock, decides freshness");
            assertTrue(context.getBean(CatalogueRefresher.class).hottest(5).contains("/api/brand"),
                    "the refresher reads the filter's own recent keys");
        });
    }
}
