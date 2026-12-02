package com.buyology.ecommerce.payment.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Locale;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A failed check must not hand out the right answer.
 *
 * <p>The mismatch line used to log the correct SHA-512 and SHA-256 signatures for whatever body the
 * sender chose. Those never expire, so anyone reading the log could post a bad signature, read the
 * good one and replay it to settle an order.
 */
class PaymobSignatureLoggingTest {

    private static final String SECRET = "test-hmac-secret";
    private static final String BODY = "{\"obj\":{\"id\":36914143,\"amount_cents\":189900,\"currency\":\"AED\","
            + "\"success\":true,\"pending\":false,\"order\":{\"id\":412345678}}}";

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(PaymobHmacValidator.class);

    @BeforeEach
    void capture() {
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void release() {
        logger.detachAppender(logs);
    }

    private static String sign(String algorithm) throws Exception {
        String concat = PaymobHmacValidator.buildConcatString(new ObjectMapper().readTree(BODY).get("obj"));
        Mac mac = Mac.getInstance(algorithm);
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), algorithm));
        return HexFormat.of().formatHex(mac.doFinal(concat.getBytes(StandardCharsets.UTF_8)));
    }

    private String logged() {
        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).collect(Collectors.joining("\n"));
    }

    @Test
    void aMismatchNeverLogsTheCorrectSignatures() throws Exception {
        assertFalse(PaymobHmacValidator.validate(BODY, "a-signature-sent-by-an-attacker", SECRET));

        String logged = logged();
        assertFalse(logged.contains(sign("HmacSHA512")), "the right SHA-512 signature must not be logged");
        assertFalse(logged.contains(sign("HmacSHA256")), "the right SHA-256 signature must not be logged");
        assertFalse(logged.contains("a-signature-sent-by-an-attacker"),
                "the sender chooses this value, so it does not belong in the log either");
    }

    @Test
    void aMismatchStillLeavesSomethingToDebugWith() {
        PaymobHmacValidator.validate(BODY, "nope", SECRET);

        assertTrue(logged().contains(PaymobHmacValidator.sha256Hex(BODY).substring(0, 12)),
                "a short hash of the body identifies the delivery without being a usable signature");
    }

    @Test
    void genuineSignaturesStillVerify() throws Exception {
        assertTrue(PaymobHmacValidator.validate(BODY, sign("HmacSHA512"), SECRET));
        assertTrue(PaymobHmacValidator.validate(BODY, sign("HmacSHA512").toUpperCase(Locale.ROOT), SECRET),
                "hex case never decided validity and must not start to");
        assertTrue(PaymobHmacValidator.validate(BODY, sign("HmacSHA256"), SECRET),
                "the SHA-256 fallback stays until Paymob confirms nothing uses it");
    }
}
