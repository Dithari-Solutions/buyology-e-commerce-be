package com.buyology.ecommerce.quiqup.controller;

import com.buyology.ecommerce.quiqup.config.QuiqupProperties;
import com.buyology.ecommerce.quiqup.domain.QuiqupTestEvent;
import com.buyology.ecommerce.quiqup.repository.QuiqupTestEventRepository;
import com.buyology.ecommerce.quiqup.service.QuiqupDeliveryStatusService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Only a delivery that verified may touch an order, whatever the settings say.
 *
 * <p>This endpoint is public, and an event applied here cancels orders and refunds customers. It used
 * to apply anything at all unless {@code quiqup.webhook-require-signature} was switched on, and that
 * defaulted to off, so anyone on the internet could post a cancelled event for any order.
 */
class QuiqupWebhookAuthenticityTest {

    private static final String SECRET = "sub_whsec_2f8c41d9e7b04a6f";
    private static final String BODY = "{\"event\":\"cancelled\",\"partner_order_id\":\"BUY-0A0B0C0D\","
            + "\"destination\":{\"contact_name\":\"Private Person\",\"contact_phone\":\"+971500000000\"}}";

    private final QuiqupProperties props = new QuiqupProperties();
    private final QuiqupTestEventRepository events = mock(QuiqupTestEventRepository.class);
    private final QuiqupDeliveryStatusService deliveries = mock(QuiqupDeliveryStatusService.class);
    private final QuiqupWebhookController controller =
            new QuiqupWebhookController(props, events, new ObjectMapper(), deliveries);

    @BeforeEach
    void dispatchIsOnAsInProduction() {
        props.setEnabled(true);
        props.setWebhookSecret(SECRET);
        props.getDispatch().setEnabled(true);
    }

    private static String sign(String secret, String timestamp, byte[] body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
        mac.update(body);
        return HexFormat.of().formatHex(mac.doFinal());
    }

    private static MockHttpServletRequest delivery(String body, String timestamp, String signature) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/quiqup/webhook");
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        request.addHeader("Content-Type", "application/json");
        if (timestamp != null) request.addHeader("X-Quiqup-Timestamp", timestamp);
        if (signature != null) request.addHeader("X-Quiqup-Signature", signature);
        return request;
    }

    private static MockHttpServletRequest signed(String body, String timestamp) throws Exception {
        return delivery(body, timestamp, sign(SECRET, timestamp, body.getBytes(StandardCharsets.UTF_8)));
    }

    private static String secondsAgo(long seconds) {
        return String.valueOf(Instant.now().getEpochSecond() - seconds);
    }

    private int receive(MockHttpServletRequest request) throws Exception {
        return controller.receive(request).getStatusCode().value();
    }

    private void assertNeverApplied() {
        verify(deliveries, never()).apply(any(), any());
    }

    private QuiqupTestEvent stored() {
        ArgumentCaptor<QuiqupTestEvent> saved = ArgumentCaptor.forClass(QuiqupTestEvent.class);
        verify(events).save(saved.capture());
        return saved.getValue();
    }

    // ── Forgery, with the setting at its shipped default ─────────────────────

    @Test
    void aForgedEventNeverReachesAnOrderWithTheSettingOff() throws Exception {
        assertFalse(props.isWebhookRequireSignature(), "this is the default the attack relied on");
        String now = secondsAgo(0);

        int status = receive(delivery(BODY, now, sign("guessed-secret", now, BODY.getBytes(StandardCharsets.UTF_8))));

        assertNeverApplied();
        assertEquals(401, status, "a real delivery that failed must show as failed so it can be replayed");
    }

    @Test
    void anUnsignedEventNeverReachesAnOrderWithTheSettingOff() throws Exception {
        int status = receive(delivery(BODY, null, null));

        assertNeverApplied();
        assertEquals(401, status);
    }

    @Test
    void aForgedEventNeverReachesAnOrderWithTheSettingOn() throws Exception {
        props.setWebhookRequireSignature(true);

        assertEquals(401, receive(delivery(BODY, secondsAgo(0), "0".repeat(64))));

        assertNeverApplied();
    }

    @Test
    void withNoSecretNothingCanVerifySoNothingIsApplied() throws Exception {
        // Dispatch off, as on a staging trial. The event is observed and goes no further.
        props.setWebhookSecret("");
        props.getDispatch().setEnabled(false);

        assertEquals(200, receive(delivery(BODY, null, null)));

        assertNeverApplied();
    }

    // ── A genuine delivery ───────────────────────────────────────────────────

    @Test
    void aVerifiedDeliveryIsAppliedOnce() throws Exception {
        assertEquals(200, receive(signed(BODY, secondsAgo(5))));

        ArgumentCaptor<JsonNode> root = ArgumentCaptor.forClass(JsonNode.class);
        verify(deliveries).apply(root.capture(), eq("cancelled"));
        assertEquals("BUY-0A0B0C0D", root.getValue().get("partner_order_id").asText());
    }

    @Test
    void aVerifiedDeliveryKeepsItsPayloadAndHeaders() throws Exception {
        receive(signed(BODY, secondsAgo(5)));

        QuiqupTestEvent saved = stored();
        assertEquals(BODY, saved.getPayload());
        assertTrue(saved.getHeaders().contains("X-Quiqup-Signature"), saved.getHeaders());
        assertEquals("cancelled", saved.getEventType());
        assertEquals(Boolean.TRUE, saved.getHmacValid());
    }

    @Test
    void aVerifiedBodyThatIsNotJsonIsWrappedAndNotApplied() throws Exception {
        assertEquals(200, receive(signed("not json", secondsAgo(5))));

        assertNeverApplied();
        assertTrue(stored().getPayload().contains("not json"));
    }

    @Test
    void aModuleSwitchedOffStaysInert() throws Exception {
        props.setEnabled(false);

        assertEquals(200, receive(delivery(BODY, null, null)));

        assertNeverApplied();
        verifyNoInteractions(events);
    }

    // ── Replays ──────────────────────────────────────────────────────────────

    @Test
    void aStaleDeliveryIsRefusedEvenWithAValidSignature() throws Exception {
        assertEquals(401, receive(signed(BODY, secondsAgo(props.getWebhookMaxAgeSeconds() + 60))));

        assertNeverApplied();
    }

    @Test
    void aStaleDeliveryIsStillKeptWholeBecauseItIsGenuine() throws Exception {
        receive(signed(BODY, secondsAgo(props.getWebhookMaxAgeSeconds() + 60)));

        assertEquals(BODY, stored().getPayload());
        assertEquals(Boolean.TRUE, stored().getHmacValid());
    }

    @Test
    void aTimestampFarInTheFutureIsRefusedToo() throws Exception {
        assertEquals(401, receive(signed(BODY, secondsAgo(-(props.getWebhookMaxAgeSeconds() + 60)))));

        assertNeverApplied();
    }

    @Test
    void aDeliveryDelayedByARetryInsideTheWindowIsApplied() throws Exception {
        assertEquals(200, receive(signed(BODY, secondsAgo(props.getWebhookMaxAgeSeconds() - 3600))));

        verify(deliveries).apply(any(), any());
    }

    @Test
    void aTimestampInMillisecondsIsUnderstood() throws Exception {
        String now = String.valueOf(Instant.now().toEpochMilli());

        assertEquals(200, receive(signed(BODY, now)));

        verify(deliveries).apply(any(), any());
    }

    @Test
    void aTimestampInIsoFormatIsUnderstood() throws Exception {
        assertEquals(200, receive(signed(BODY, Instant.now().toString())));
        verify(deliveries).apply(any(), any());

        reset(deliveries);
        assertEquals(401, receive(signed(BODY, Instant.now().minusSeconds(999_999).toString())));
        assertNeverApplied();
    }

    @Test
    void aSignedTimestampWeCannotReadIsNotAReasonToDropACourierUpdate() throws Exception {
        // Quiqup do not document the format. The value is inside the signature, so nobody without the
        // secret can choose it, and a format change must not stop every order moving.
        assertEquals(200, receive(signed(BODY, "next-tuesday")));

        verify(deliveries).apply(any(), any());
    }

    @Test
    void theWindowCanBeTurnedOffForAnOldReplay() throws Exception {
        props.setWebhookMaxAgeSeconds(0);

        assertEquals(200, receive(signed(BODY, secondsAgo(9_999_999))));

        verify(deliveries).apply(any(), any());
    }

    // ── Partner cancellations ────────────────────────────────────────────────

    @Test
    void aCancellationQuiqupCannotConfirmAsksToBeDeliveredAgain() throws Exception {
        doThrow(new QuiqupDeliveryStatusService.PartnerCancelUnconfirmed("job could not be read"))
                .when(deliveries).apply(any(), any());

        assertEquals(503, receive(signed(BODY, secondsAgo(5))), "a retry can fix this one");

        assertEquals(BODY, stored().getPayload(), "and it stays on record while it waits");
    }

    @Test
    void anyOtherFailureToApplyIsStillRecordedAndAnswered200() throws Exception {
        doThrow(new IllegalStateException("a mapping bug")).when(deliveries).apply(any(), any());

        assertEquals(200, receive(signed(BODY, secondsAgo(5))), "a retry cannot fix a bug");
    }

    // ── What is kept of a rejected delivery ──────────────────────────────────

    @Test
    void aRejectedDeliveryKeepsOnlyAHashSizeSourceAndTime() throws Exception {
        MockHttpServletRequest request = delivery(BODY, secondsAgo(0), "0".repeat(64));
        request.setRemoteAddr("203.0.113.9");
        request.addHeader("X-Anything", "attacker chosen text");

        receive(request);

        QuiqupTestEvent saved = stored();
        assertEquals(Boolean.FALSE, saved.getHmacValid(), "the Webhooks tab still shows it failed");
        assertNull(saved.getEventType(), "a name taken from an unverified body");
        assertNull(saved.getHeaders());
        assertEquals("203.0.113.9", saved.getSourceIp());
        assertFalse(saved.getPayload().contains("Private Person"), saved.getPayload());
        JsonNode summary = new ObjectMapper().readTree(saved.getPayload());
        assertTrue(summary.get("rejected").asBoolean());
        assertEquals(BODY.getBytes(StandardCharsets.UTF_8).length, summary.get("bytes").asInt());
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(BODY.getBytes(StandardCharsets.UTF_8))), summary.get("sha256").asText());
    }

    @Test
    void aRejectedDeliveryStillSaysWhetherItCarriedASignature() throws Exception {
        // Which of these it was is the first thing to know when a real delivery fails.
        receive(delivery(BODY, null, null));

        JsonNode summary = new ObjectMapper().readTree(stored().getPayload());
        assertFalse(summary.get("signaturePresent").asBoolean());
        assertFalse(summary.get("timestampPresent").asBoolean());
    }

    @Test
    void anUnverifiableDeliveryIsTreatedAsRejected() throws Exception {
        props.setWebhookSecret("");
        props.getDispatch().setEnabled(false);

        receive(delivery(BODY, null, null));

        QuiqupTestEvent saved = stored();
        assertNull(saved.getHmacValid(), "'not configured' stays distinguishable from 'did not verify'");
        assertFalse(saved.getPayload().contains("Private Person"));
    }

    @Test
    void anOverlongSourceCannotKeepARejectedDeliveryOffTheRecord() throws Exception {
        // The column holds 64 characters. Too long a value used to fail the insert, and the row.
        MockHttpServletRequest request = delivery(BODY, null, null);
        request.addHeader("X-Forwarded-For", "x".repeat(500));

        receive(request);

        assertEquals(64, stored().getSourceIp().length());
    }
}
