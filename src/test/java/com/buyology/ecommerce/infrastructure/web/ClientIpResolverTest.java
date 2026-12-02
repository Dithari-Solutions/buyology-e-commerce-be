package com.buyology.ecommerce.infrastructure.web;

import jakarta.servlet.http.HttpServletRequestWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.*;

/** Which address a request is counted against (FIX-08). */
class ClientIpResolverTest {

    private static final String PROXY = "10.10.0.1";

    private static MockHttpServletRequest from(String peer, String xff) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(peer);
        if (xff != null) {
            request.addHeader("X-Forwarded-For", xff);
        }
        return request;
    }

    @Test
    void offByDefaultTheHeadersAreIgnored() {
        assertEquals(PROXY, ClientIpResolver.untrusting().resolve(from(PROXY, "1.2.3.4")));
    }

    @Test
    void theClientTypedLeftEndNeverCounts() {
        // Cloudflare and nginx append, so the left end is whatever the client sent.
        ClientIpResolver trusting = new ClientIpResolver(true, "", "");
        assertEquals("203.0.113.7", trusting.resolve(from(PROXY, "6.6.6.6, 203.0.113.7")));
    }

    @Test
    void withAProxyListOurOwnHopsAreSkippedFromTheRight() {
        ClientIpResolver resolver = new ClientIpResolver(true, "10.10.0.0/24, 172.16.0.5", "");
        assertEquals("203.0.113.7", resolver.resolve(from(PROXY, "6.6.6.6, 203.0.113.7, 172.16.0.5")));
    }

    @Test
    void headersFromAPeerThatIsNotOurProxyAreNotBelieved() {
        ClientIpResolver resolver = new ClientIpResolver(true, "10.10.0.1", "");
        assertEquals("198.51.100.9", resolver.resolve(from("198.51.100.9", "1.2.3.4")));
    }

    @Test
    void aHeaderTheProxySetsWinsWhenConfigured() {
        ClientIpResolver resolver = new ClientIpResolver(true, "10.10.0.1", "CF-Connecting-IP");
        MockHttpServletRequest request = from(PROXY, "6.6.6.6, 203.0.113.7");
        request.addHeader("CF-Connecting-IP", "2001:db8::42");
        assertEquals("2001:db8::42", resolver.resolve(request));

        MockHttpServletRequest junk = from(PROXY, null);
        junk.addHeader("CF-Connecting-IP", "not-an-address.example");
        assertEquals(PROXY, resolver.resolve(junk), "a value that is no address falls back to the peer");
    }

    @Test
    void anythingLeftOfAHopThatIsNoAddressIsDiscarded() {
        ClientIpResolver resolver = new ClientIpResolver(true, "10.10.0.1", "");
        assertEquals("203.0.113.7", resolver.resolve(from(PROXY, "garbage, 203.0.113.7")));
        assertEquals(PROXY, resolver.resolve(from(PROXY, "203.0.113.7, evil.example")));
    }

    @Test
    void hostNamesAndOutOfRangeNumbersAreNeverLookedUp() {
        assertNull(ClientIpResolver.literal("localhost"));
        assertNull(ClientIpResolver.literal("999.1.1.1"));
        assertEquals("1.2.3.4", ClientIpResolver.literal("1.2.3.4:5678"));
        assertEquals("2001:db8::1", ClientIpResolver.literal("[2001:db8::1]:443"));
    }

    @Test
    void thePeerIsReadFromBeneathAnyWrapper() {
        // Spring's ForwardedHeaderFilter wraps the request and answers getRemoteAddr from the header.
        MockHttpServletRequest raw = from(PROXY, "6.6.6.6");
        HttpServletRequestWrapper wrapped = new HttpServletRequestWrapper(raw) {
            @Override public String getRemoteAddr() { return "6.6.6.6"; }
        };
        assertEquals(PROXY, ClientIpResolver.untrusting().resolve(wrapped));
    }

    @Test
    void aMistypedProxyListStopsStartup() {
        assertThrows(IllegalStateException.class, () -> new ClientIpResolver(true, "10.10.0.1/40", ""));
        assertThrows(IllegalStateException.class, () -> new ClientIpResolver(true, "proxy.internal", ""));
    }
}
