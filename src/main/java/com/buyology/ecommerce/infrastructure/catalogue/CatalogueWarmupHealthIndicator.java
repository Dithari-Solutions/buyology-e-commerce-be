package com.buyology.ecommerce.infrastructure.catalogue;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

/**
 * Keeps a freshly started replica out of HAProxy while it loads the hottest catalogue pages.
 *
 * <p>OUT_OF_SERVICE (HTTP 503 on /actuator/health) only while {@link CatalogueRefresher#isHoldingTraffic()}:
 * at most {@link CatalogueCacheSettings#warmupHold()} after the web server starts, and only when the
 * other replica reported serving moments before. Otherwise UP, exactly as before this existed. The
 * deploy gate waits for HTTP 200 and allows several minutes, so the hold delays a rollout by at most
 * the hold, and never fails one.
 */
public class CatalogueWarmupHealthIndicator implements HealthIndicator {

    private final CatalogueRefresher refresher;

    public CatalogueWarmupHealthIndicator(CatalogueRefresher refresher) {
        this.refresher = refresher;
    }

    @Override
    public Health health() {
        if (refresher.isHoldingTraffic()) {
            return Health.outOfService().withDetail("reason", "warming the catalogue cache").build();
        }
        return Health.up().build();
    }
}
