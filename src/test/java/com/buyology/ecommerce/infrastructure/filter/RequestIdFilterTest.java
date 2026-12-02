package com.buyology.ecommerce.infrastructure.filter;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * One id per request, in every log line it causes and in the response, and gone before the thread serves
 * the next request. A header the caller sent is taken only when it looks like an id: anything else could
 * be an attempt to write into the logs.
 */
class RequestIdFilterTest {

    private static final String UUID_SHAPE = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$";

    private final RequestIdFilter filter = new RequestIdFilter();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    private record Seen(String inMdc, String inResponse, String afterwards) {
    }

    private Seen run(MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> inMdc = new AtomicReference<>();
        FilterChain chain = (req, res) -> inMdc.set(MDC.get(RequestIdFilter.MDC_KEY));
        filter.doFilter(request, response, chain);
        return new Seen(inMdc.get(), response.getHeader(RequestIdFilter.HEADER), MDC.get(RequestIdFilter.MDC_KEY));
    }

    private static MockHttpServletRequest withHeader(String value) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/product");
        if (value != null) request.addHeader(RequestIdFilter.HEADER, value);
        return request;
    }

    @Test
    void anIdFromNginxIsKeptLoggedAndEchoed() throws Exception {
        String nginx = "4f6c2a9e1b7d43c08a5e9f1d2c3b4a59";
        Seen seen = run(withHeader(nginx));
        assertEquals(nginx, seen.inMdc());
        assertEquals(nginx, seen.inResponse());
        assertNull(seen.afterwards(), "the next request on this thread must not inherit it");
    }

    @Test
    void theEdgesOfWhatIsAccepted() throws Exception {
        assertEquals("abcd-123", run(withHeader("abcd-123")).inMdc());
        assertEquals("A".repeat(64), run(withHeader("A".repeat(64))).inMdc());
    }

    @Test
    void anythingElseGetsAFreshId() throws Exception {
        for (String bad : List.of("short", "A".repeat(65), "abc def ghi", "abcdefgh\r\nfake log line",
                "abcdefgh_ijk", "abcdefgh;drop", "", "ünïcödé-id")) {
            Seen seen = run(withHeader(bad));
            assertTrue(seen.inMdc().matches(UUID_SHAPE), bad + " gave " + seen.inMdc());
            assertEquals(seen.inMdc(), seen.inResponse(), bad);
            assertNotEquals(bad, seen.inResponse());
        }
        Seen none = run(withHeader(null));
        assertTrue(none.inMdc().matches(UUID_SHAPE));
        assertEquals(none.inMdc(), none.inResponse());
    }

    @Test
    void theMdcIsClearedEvenWhenTheRequestFails() {
        FilterChain failing = (req, res) -> {
            throw new IllegalStateException("boom");
        };
        assertThrows(IllegalStateException.class,
                () -> filter.doFilter(withHeader("abcdefgh-1234"), new MockHttpServletResponse(), failing));
        assertNull(MDC.get(RequestIdFilter.MDC_KEY));
    }

    @Test
    void theErrorDispatchKeepsTheIdTheRequestWasGiven() throws Exception {
        MockHttpServletRequest request = withHeader(null);
        String first = run(request).inResponse();
        // Tomcat replays the same request for the error page once the first pass is over.
        request.setDispatcherType(DispatcherType.ERROR);
        assertEquals(first, run(request).inMdc());
    }
}
