package com.buyology.ecommerce.distributor.payment;

import com.buyology.ecommerce.distributor.payment.service.StripeSignatureVerifier;
import com.buyology.ecommerce.distributor.payment.service.StripeSignatureVerifier.Result;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** Stripe-Signature: HMAC-SHA256 over "t.body", any v1 may match, five minutes of tolerance. */
class StripeSignatureVerifierTest {

    private static final String SECRET = "whsec_test_0123456789abcdef";
    private static final byte[] BODY = "{\"id\":\"evt_1\",\"type\":\"payment_intent.succeeded\"}".getBytes(StandardCharsets.UTF_8);
    private static final long NOW = 1_764_417_600L;

    @Test
    void aGoodSignature() {
        String header = StripeSignatureVerifier.header(BODY, SECRET, NOW - 10);
        assertThat(StripeSignatureVerifier.verify(BODY, header, SECRET, 300, NOW)).isEqualTo(Result.VALID);
    }

    @Test
    void anotherSecretOrAChangedBodyIsRefused() {
        String header = StripeSignatureVerifier.header(BODY, "whsec_someone_else", NOW);
        assertThat(StripeSignatureVerifier.verify(BODY, header, SECRET, 300, NOW)).isEqualTo(Result.BAD_SIGNATURE);
        String good = StripeSignatureVerifier.header(BODY, SECRET, NOW);
        byte[] tampered = "{\"id\":\"evt_1\",\"type\":\"payment_intent.succeeded \"}".getBytes(StandardCharsets.UTF_8);
        assertThat(StripeSignatureVerifier.verify(tampered, good, SECRET, 300, NOW)).isEqualTo(Result.BAD_SIGNATURE);
    }

    @Test
    void aStaleDeliveryIsRefusedEvenWithAValidSignature() {
        String header = StripeSignatureVerifier.header(BODY, SECRET, NOW - 301);
        assertThat(StripeSignatureVerifier.verify(BODY, header, SECRET, 300, NOW)).isEqualTo(Result.STALE);
        String future = StripeSignatureVerifier.header(BODY, SECRET, NOW + 301);
        assertThat(StripeSignatureVerifier.verify(BODY, future, SECRET, 300, NOW)).isEqualTo(Result.STALE);
    }

    @Test
    void anyOfSeveralV1SignaturesMayMatch() {
        String good = StripeSignatureVerifier.header(BODY, SECRET, NOW);
        String v1 = good.substring(good.indexOf("v1=") + 3);
        String header = "t=" + NOW + ",v1=" + "0".repeat(64) + ",v0=abc,v1=" + v1;
        assertThat(StripeSignatureVerifier.verify(BODY, header, SECRET, 300, NOW)).isEqualTo(Result.VALID);
    }

    @Test
    void missingAndMalformedHeaders() {
        assertThat(StripeSignatureVerifier.verify(BODY, null, SECRET, 300, NOW)).isEqualTo(Result.MISSING);
        assertThat(StripeSignatureVerifier.verify(BODY, " ", SECRET, 300, NOW)).isEqualTo(Result.MISSING);
        assertThat(StripeSignatureVerifier.verify(BODY, "v1=abc", SECRET, 300, NOW)).isEqualTo(Result.MALFORMED);
        assertThat(StripeSignatureVerifier.verify(BODY, "t=abc,v1=abc", SECRET, 300, NOW)).isEqualTo(Result.MALFORMED);
        assertThat(StripeSignatureVerifier.verify(BODY, "t=" + NOW, SECRET, 300, NOW)).isEqualTo(Result.MALFORMED);
    }
}
