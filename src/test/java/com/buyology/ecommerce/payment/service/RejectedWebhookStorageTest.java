package com.buyology.ecommerce.payment.service;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static com.buyology.ecommerce.payment.service.PaymobCallbackFixture.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A delivery that failed its signature is a fact worth keeping, not a body worth storing.
 *
 * <p>Any JSON a stranger posted used to land whole in an append-only table, with no limit and no
 * login. Keeping a hash, the size, the source and the time still shows the attempt and identifies a
 * repeat, and the Service Health page's invalid-signature count keeps working from the same row.
 */
class RejectedWebhookStorageTest {

    private static final String FORGED =
            "{\"obj\":{\"id\":1,\"billing_data\":{\"email\":\"victim@example.com\"},\"filler\":\"xxxxxxxxxx\"}}";

    private final PaymobCallbackFixture f = new PaymobCallbackFixture();

    @Test
    void aBadSignatureKeepsOnlyAHashSizeAndSource() throws Exception {
        assertTrue(f.service.handleWebhook(FORGED, "bad-signature", "203.0.113.9"));

        var stored = f.storedEvents();
        assertEquals(1, stored.size());
        assertFalse(stored.get(0).isHmacValid());
        assertEquals("Invalid HMAC", stored.get(0).getError());
        assertNull(stored.get(0).getTransaction());

        String payload = stored.get(0).getPayload();
        assertFalse(payload.contains("victim@example.com"), payload);
        assertFalse(payload.contains("filler"), payload);
        JsonNode summary = JSON.readTree(payload);
        assertTrue(summary.get("rejected").asBoolean());
        assertEquals(PaymobHmacValidator.sha256Hex(FORGED), summary.get("sha256").asText());
        assertEquals(FORGED.getBytes(StandardCharsets.UTF_8).length, summary.get("bytes").asInt());
        assertEquals("203.0.113.9", summary.get("source").asText());
    }

    @Test
    void aBodyThatIsNotJsonIsRecordedInsteadOfFailingTheInsert() throws Exception {
        // The column is jsonb, so storing this as sent was an error and a 500.
        f.service.handleWebhook("<html>not json</html>", "bad-signature", "203.0.113.9");

        assertTrue(JSON.readTree(f.storedEvents().get(0).getPayload()).get("rejected").asBoolean());
    }

    @Test
    void aMissingSignatureIsRecordedTheSameWay() throws Exception {
        f.service.handleWebhook(FORGED, null, null);

        var stored = f.storedEvents();
        assertFalse(stored.get(0).isHmacValid());
        assertFalse(stored.get(0).getPayload().contains("victim@example.com"));
    }

    @Test
    void aGenuineDeliveryKeepsItsWholePayload() {
        // Disputes, reconciliation and the card backfills read these rows.
        f.paymobAnswers(paidTransaction());
        PaymobCallbackFixture.Delivery delivery = f.signed(paidTransaction());

        f.service.handleWebhook(delivery.payload(), delivery.hmac(), "203.0.113.9");

        var stored = f.storedEvents();
        assertTrue(stored.get(0).isHmacValid());
        assertEquals(delivery.payload(), stored.get(0).getPayload());
    }
}
