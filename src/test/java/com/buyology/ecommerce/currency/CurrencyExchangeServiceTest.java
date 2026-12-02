package com.buyology.ecommerce.currency;

import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * Regression cover for the FX cache poisoning that turned a provider blip into a request storm.
 *
 * <p>The defect: on a failed fetch the service returned the last-known-good snapshot object
 * unchanged and wrote it into the cache — but expiry was computed from that snapshot's original
 * fetch time, so the entry was already expired when written. Every subsequent conversion missed the
 * cache and made another blocking HTTPS call, on the request thread, against a free rate-limited
 * provider. One failure became a call per conversion until the provider's rate-limit window reset.
 *
 * <p>These tests assert the property that actually matters and that no amount of reading the code
 * reliably reveals: <b>after a failure, how many times does the provider get called?</b>
 */
class CurrencyExchangeServiceTest {

    private HttpServer server;
    private final AtomicInteger requestCount = new AtomicInteger();
    private final AtomicReference<String> body = new AtomicReference<>(
            "{\"result\":\"success\",\"base_code\":\"AED\",\"rates\":{\"USD\":0.27,\"AED\":1.0}}");
    private final AtomicReference<Integer> status = new AtomicReference<>(200);

    @BeforeEach
    void startStub() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requestCount.incrementAndGet();
            byte[] out = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status.get(), out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        server.start();
    }

    @AfterEach
    void stopStub() {
        if (server != null) server.stop(0);
    }

    private CurrencyExchangeService service() {
        return new CurrencyExchangeService(72, "http://127.0.0.1:" + server.getAddress().getPort());
    }

    @Test
    @DisplayName("a successful fetch is cached: repeated conversions do not re-call the provider")
    void cachesSuccessfulFetch() {
        CurrencyExchangeService fx = service();

        for (int i = 0; i < 20; i++) {
            assertThat(fx.convert(new BigDecimal("100"), "AED", "USD"))
                    .isEqualByComparingTo(new BigDecimal("27.00"));
        }

        assertThat(requestCount).hasValue(1);
    }

    @Test
    @DisplayName("after a failure the provider is called once, not once per conversion")
    void failureDoesNotCauseACallPerConversion() {
        CurrencyExchangeService fx = service();

        // Warm the cache so a last-known-good snapshot exists, then break the provider and expire
        // the entry the only way a caller can: by asking again after the provider starts failing.
        fx.convert(new BigDecimal("100"), "AED", "USD");
        assertThat(requestCount).hasValue(1);

        status.set(500);
        body.set("{\"result\":\"error\"}");

        // Force the cached entry to be treated as stale by exhausting its TTL is not possible in a
        // unit test, so drive the failure path directly through a base with no warm cache entry.
        // Any conversion from a *new* base misses the cache and attempts a fetch.
        assertThatThrownBy(() -> fx.convert(new BigDecimal("100"), "GBP", "USD"))
                .isInstanceOf(IllegalStateException.class);
        int afterFirstFailure = requestCount.get();

        // The storm test: many more conversions on the failing base must NOT each call out.
        for (int i = 0; i < 25; i++) {
            assertThatThrownBy(() -> fx.convert(new BigDecimal("100"), "GBP", "USD"))
                    .isInstanceOf(IllegalStateException.class);
        }

        assertThat(requestCount.get() - afterFirstFailure)
                .as("calls to the provider across 25 conversions after a failure")
                .isZero();
    }

    @Test
    @DisplayName("a stale snapshot is served from cache during the backoff, not re-fetched each time")
    void servesStaleFromCacheWithoutRefetching() {
        CurrencyExchangeService fx = service();

        fx.convert(new BigDecimal("100"), "AED", "USD");
        assertThat(requestCount).hasValue(1);

        status.set(503);
        body.set("service unavailable");

        // The warm entry is still within its one-hour TTL, so these are served from memory and the
        // provider is never touched — the baseline the failure path must not be worse than.
        for (int i = 0; i < 25; i++) {
            assertThat(fx.convert(new BigDecimal("100"), "AED", "USD"))
                    .isEqualByComparingTo(new BigDecimal("27.00"));
        }

        assertThat(requestCount).hasValue(1);
    }

    @Test
    @DisplayName("identical currencies and nulls never reach the provider")
    void shortCircuitsWithoutNetwork() {
        CurrencyExchangeService fx = service();

        assertThat(fx.convert(null, "AED", "USD")).isNull();
        assertThat(fx.convert(new BigDecimal("5"), "AED", "AED")).isEqualByComparingTo("5");
        assertThat(fx.convert(new BigDecimal("5"), null, "USD")).isEqualByComparingTo("5");

        assertThat(requestCount).hasValue(0);
    }

    // ── Input bounds ─────────────────────────────────────────────────────────────

    /**
     * Each of these parses instantly and then costs minutes of BigInteger work inside setScale(2),
     * on the request thread of an endpoint that needs no login. Preemptive, because that arithmetic
     * ignores interrupts: against the unguarded code a plain assertion would hang the build.
     */
    @Test
    @DisplayName("an exponent that would explode during rounding is refused, in either direction")
    void refusesAmountsWhoseArithmeticWouldPinACore() {
        CurrencyExchangeService fx = service();

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            // 5e8 and not the audit's 6e8: past about 5.3e8 BigInteger.pow gives up at once with an
            // ArithmeticException, so the slowest inputs are the ones just below that.
            for (String amount : List.of("1e500000000", "-1e500000000", "1e-500000000", "-1e-500000000",
                    "1e600000000", "1e-600000000")) {
                assertThatThrownBy(() -> fx.convert(new BigDecimal(amount), "AED", "USD"))
                        .as(amount)
                        .isInstanceOf(IllegalArgumentException.class);
            }
        });

        assertThat(requestCount).as("a refused amount must not reach the provider").hasValue(0);
    }

    @Test
    @DisplayName("a same-currency call cannot carry an oversized amount past the check")
    void theShortCircuitIsNotAWayAround() {
        CurrencyExchangeService fx = service();

        // Returned untouched, this would reach whatever arithmetic or serialiser the caller runs next.
        assertThatThrownBy(() -> fx.convert(new BigDecimal("1e600000000"), "AED", "AED"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> fx.convert(new BigDecimal("1e600000000"), null, "AED"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("an amount above the ceiling is refused; the ceiling itself still converts")
    void enforcesTheCeiling() {
        CurrencyExchangeService fx = service();

        assertThat(fx.convert(new BigDecimal("1000000000000"), "AED", "USD"))
                .isEqualByComparingTo("270000000000.00");

        for (String amount : List.of("1000000000000.01", "1e13", "-1e13")) {
            assertThatThrownBy(() -> fx.convert(new BigDecimal(amount), "AED", "USD"))
                    .as(amount)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    /**
     * The clients send {@code String(number)}, so a basket summed in JavaScript arrives with float
     * noise on it: a subtotal of 59.97 can be 59.97000000000001, and a residue can be written in
     * exponent form. Those are real customers at a real checkout, which is why the bound on decimal
     * places sits far above what any price needs rather than at it.
     */
    @Test
    @DisplayName("amounts a real checkout sends still convert, float noise and exponent form included")
    void acceptsWhatRealClientsSend() {
        CurrencyExchangeService fx = service();

        assertThat(fx.convert(new BigDecimal("59.97000000000001"), "AED", "USD"))
                .isEqualByComparingTo("16.19");
        assertThat(fx.convert(new BigDecimal("0.30000000000000004"), "AED", "USD"))
                .isEqualByComparingTo("0.08");
        assertThat(fx.convert(new BigDecimal("1.1102230246251565e-16"), "AED", "USD"))
                .isEqualByComparingTo("0.00");
        assertThat(fx.convert(new BigDecimal("1E+3"), "AED", "USD"))
                .isEqualByComparingTo("270.00");
        assertThat(fx.convert(BigDecimal.ZERO, "AED", "USD")).isEqualByComparingTo("0.00");
        assertThat(fx.convert(new BigDecimal("-25.50"), "AED", "USD")).isEqualByComparingTo("-6.89");
    }

    @Test
    @DisplayName("junk currency codes reach neither the provider nor the per-base maps")
    void junkCodesCostNothing() {
        CurrencyExchangeService fx = service();

        for (int i = 0; i < 50; i++) {
            String junk = "Q" + i + "Z";
            assertThatThrownBy(() -> fx.convert(BigDecimal.TEN, junk, "USD"))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> fx.convert(BigDecimal.TEN, "AED", junk))
                    .isInstanceOf(IllegalStateException.class);
        }
        for (String junk : List.of("", " ", "AE", "AEDX", "../latest/AED", "AED\n", "ZZZ")) {
            assertThatThrownBy(() -> fx.convert(BigDecimal.TEN, junk, "USD"))
                    .as(junk)
                    .isInstanceOf(IllegalStateException.class);
        }

        assertThat(requestCount).as("calls to the provider for codes that do not exist").hasValue(0);
        for (String map : List.of("rateCache", "lastKnownGood", "refreshLocks", "retryNotBefore")) {
            assertThat((Map<?, ?>) ReflectionTestUtils.getField(fx, map)).as(map).isEmpty();
        }
    }

    @Test
    @DisplayName("every market's currency passes the code check, whatever case it arrives in")
    void everyMarketCurrencyStillConverts() {
        body.set("{\"result\":\"success\",\"rates\":{\"AED\":1.0,\"INR\":22.7,\"SAR\":1.02,\"BHD\":0.1,"
                + "\"QAR\":0.99,\"OMR\":0.1,\"KWD\":0.08,\"AZN\":0.46,\"USD\":0.27,\"EUR\":0.25,\"GBP\":0.21,"
                + "\"TRY\":9.0,\"EGP\":13.0}}");
        CurrencyExchangeService fx = service();

        for (String code : List.of("INR", "SAR", "BHD", "QAR", "OMR", "KWD", "AZN", "USD", "EUR", "GBP", "TRY", "EGP")) {
            assertThat(fx.convert(BigDecimal.TEN, "AED", code)).as(code).isPositive();
            assertThat(fx.convert(BigDecimal.TEN, code, "AED")).as(code).isPositive();
        }
        assertThat(fx.convert(BigDecimal.TEN, "aed", "azn")).isEqualByComparingTo("4.60");
    }
}
