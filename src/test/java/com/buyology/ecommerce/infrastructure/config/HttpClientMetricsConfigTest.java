package com.buyology.ecommerce.infrastructure.config;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.metrics.export.simple.SimpleMetricsExportAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Proves a value in a URL's query string cannot become a metric label, however the URL was built.
 *
 * <p>Nothing here is simulated above the socket. A real RestTemplate reports to a real Prometheus
 * registry the way production does, and the assertion is on the scrape text, which is what
 * {@code /actuator/prometheus} serves. The URL is concatenated on purpose: that is the mistake that put
 * customers' Google ID tokens on that page, and this filter exists for the next time it is made.
 */
class HttpClientMetricsConfigTest {

    private static final String TOKEN = "eyJhbGciOiJSUzI1NiJ9.customer-claims.signature";

    private final PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    private final RestTemplate rest = new RestTemplate();
    private MockRestServiceServer server;

    @BeforeEach
    void instrument() {
        registry.config().meterFilter(new HttpClientMetricsConfig().httpClientUriQueryFilter());
        ObservationRegistry observations = ObservationRegistry.create();
        observations.observationConfig().observationHandler(new DefaultMeterObservationHandler(registry));
        rest.setObservationRegistry(observations);
        server = MockRestServiceServer.bindTo(rest).build();
    }

    @Test
    void aConcatenatedTokenReachesNeitherTheFinishedNorTheActiveTimer() {
        // The scrape taken mid-call is the one that sees http.client.requests.active: that timer exists
        // only while the request is open, and it carries the uri tag from the start.
        AtomicReference<String> duringTheCall = new AtomicReference<>();
        server.expect(anything()).andRespond(request -> {
            duringTheCall.set(registry.scrape());
            return withSuccess("{}", MediaType.APPLICATION_JSON).createResponse(request);
        });

        rest.getForEntity("https://oauth2.googleapis.com/tokeninfo?id_token=" + TOKEN, Map.class);

        assertTrue(duringTheCall.get().contains("http_client_requests_active_seconds"),
                "the active timer must exist mid-call, or this test proves nothing about it");
        assertFalse(duringTheCall.get().contains("customer-claims"), "token in the active timer");
        String afterTheCall = registry.scrape();
        assertTrue(afterTheCall.contains("uri=\"/tokeninfo\""), "the path must survive");
        assertFalse(afterTheCall.contains("customer-claims"), "token in the finished timer");
        assertFalse(afterTheCall.contains("id_token"), "the parameter name goes with its value");
    }

    @Test
    void manyTokensCollapseIntoOneMeterRatherThanOneEach() {
        server.expect(ExpectedCount.times(5), anything()).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        for (int i = 0; i < 5; i++) {
            rest.getForEntity("https://oauth2.googleapis.com/tokeninfo?id_token=token-" + i, Map.class);
        }

        assertEquals(1, registry.get("http.client.requests").timers().size());
    }

    @Test
    void aTemplatedUrlKeepsItsPathAndLosesItsPlaceholders() {
        server.expect(anything()).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        rest.getForEntity("https://oauth2.googleapis.com/tokeninfo?id_token={idToken}", Map.class, TOKEN);

        assertEquals("/tokeninfo", registry.get("http.client.requests").timer().getId().getTag("uri"));
    }

    @Test
    void leavesEverythingElseAlone() {
        MeterRegistry filtered = new SimpleMeterRegistry();
        filtered.config().meterFilter(new HttpClientMetricsConfig().httpClientUriQueryFilter());

        assertEquals("/v1/intention/", filtered.timer("http.client.requests", "uri", "/v1/intention/").getId().getTag("uri"));
        // Not an outbound-call meter, so not this filter's business.
        assertEquals("/a?b=c", filtered.timer("some.other.timer", "uri", "/a?b=c").getId().getTag("uri"));

        Meter.Id kept = filtered.timer("http.client.requests", "uri", "/x?secret=1", "method", "GET", "status", "200").getId();
        assertEquals("/x", kept.getTag("uri"));
        assertEquals("GET", kept.getTag("method"));
        assertEquals("200", kept.getTag("status"));
    }

    @Test
    void aFragmentIsCutToo() {
        MeterRegistry filtered = new SimpleMeterRegistry();
        filtered.config().meterFilter(new HttpClientMetricsConfig().httpClientUriQueryFilter());

        assertEquals("/callback", filtered.timer("http.client.requests", "uri", "/callback#access_token=abc").getId().getTag("uri"));
    }

    @Test
    void isActuallyAppliedToTheRegistryTheApplicationBuilds() {
        // The rest of this class hands the filter to a registry by hand. This is the half that fails
        // if the bean ever stops reaching Boot's registries.
        new ApplicationContextRunner()
                .withUserConfiguration(HttpClientMetricsConfig.class)
                .withConfiguration(AutoConfigurations.of(MetricsAutoConfiguration.class,
                        CompositeMeterRegistryAutoConfiguration.class, SimpleMetricsExportAutoConfiguration.class))
                .run(context -> {
                    MeterRegistry built = context.getBean(MeterRegistry.class);
                    built.timer("http.client.requests", "uri", "/tokeninfo?id_token=" + TOKEN);
                    assertEquals("/tokeninfo", built.get("http.client.requests").timer().getId().getTag("uri"));
                });
    }
}
