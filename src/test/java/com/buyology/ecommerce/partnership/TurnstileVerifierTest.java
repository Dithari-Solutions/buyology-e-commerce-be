package com.buyology.ecommerce.partnership;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** The optional Cloudflare Turnstile check on the partner form (BIZ-01). */
class TurnstileVerifierTest {

    private static final String URL = "https://challenges.cloudflare.com/turnstile/v0/siteverify";
    private final RestTemplate rest = new RestTemplate();
    private final MockRestServiceServer cloudflare = MockRestServiceServer.bindTo(rest).build();

    private TurnstileVerifier verifier(String secret) {
        return new TurnstileVerifier(rest, secret, URL);
    }

    private static int status(Runnable call) {
        return assertThrows(ResponseStatusException.class, call::run).getStatusCode().value();
    }

    @Test
    void withNoSecretNothingIsCheckedAndNoCallIsMade() {
        TurnstileVerifier off = verifier("");
        assertFalse(off.isEnabled());
        assertDoesNotThrow(() -> off.verify(null));
        cloudflare.verify();
    }

    @Test
    void withASecretAMissingTokenIsRefusedWithoutACall() {
        assertEquals(400, status(() -> verifier("s3cret").verify(null)));
        assertEquals(400, status(() -> verifier("s3cret").verify("  ")));
        cloudflare.verify();
    }

    @Test
    void aTokenCloudflareAcceptsPasses() {
        cloudflare.expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andExpect(content().formDataContains(java.util.Map.of("secret", "s3cret", "response", "good")))
                .andRespond(withSuccess("{\"success\":true}", MediaType.APPLICATION_JSON));

        assertDoesNotThrow(() -> verifier("s3cret").verify("good"));
        cloudflare.verify();
    }

    @Test
    void aTokenCloudflareRefusesIs400() {
        cloudflare.expect(requestTo(URL))
                .andRespond(withSuccess("{\"success\":false,\"error-codes\":[\"invalid-input-response\"]}", MediaType.APPLICATION_JSON));

        assertEquals(400, status(() -> verifier("s3cret").verify("bad")));
    }

    @Test
    void cloudflareBeingDownIsAnHonest503() {
        cloudflare.expect(requestTo(URL)).andRespond(withServerError());

        assertEquals(503, status(() -> verifier("s3cret").verify("token")));
    }
}
