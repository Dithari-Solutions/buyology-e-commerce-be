package com.buyology.ecommerce.infrastructure.config;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.config.MeterFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Keeps query strings out of the outbound HTTP metrics.
 *
 * <p>RestTemplate reports the URL string it is handed as the {@code uri} tag of
 * {@code http.client.requests}, and of the {@code http.client.requests.active} timer that exists while
 * the call runs. A URL built by concatenation therefore becomes a tag, and {@code /actuator/prometheus}
 * published customers' Google ID tokens that way. The callers now use URI variables. This filter is the
 * second line for the next caller that forgets: a value in a query string cannot reach a tag, however
 * the URL was built. A value in the PATH can, which is why URI variables stay the primary fix.
 */
@Configuration
public class HttpClientMetricsConfig {

    private static final String METER_PREFIX = "http.client.requests";
    private static final String URI_TAG = "uri";

    @Bean
    MeterFilter httpClientUriQueryFilter() {
        return new MeterFilter() {
            @Override
            public Meter.Id map(Meter.Id id) {
                String uri = id.getTag(URI_TAG);
                if (uri == null || !id.getName().startsWith(METER_PREFIX)) return id;
                String path = uri.split("[?#]", 2)[0];
                return path.equals(uri) ? id : id.replaceTags(Tags.of(id.getTagsAsIterable()).and(URI_TAG, path));
            }
        };
    }
}
