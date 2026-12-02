package com.buyology.ecommerce.monitor;

import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The monitor token is a bearer secret with no user and no expiry, so a weak one must stop the start-up,
 * and nothing about it may leak: not in an error, not in a toString, not in a hash anyone could rebuild
 * without it.
 */
class MonitorTokenTest {

    private static final String TOKEN = "sentinel-unit-test-token-0123456789abcdef";

    @Test
    void emptyMeansOffAndMatchesNothing() {
        for (String configured : new String[] {null, ""}) {
            MonitorToken token = new MonitorToken(configured);
            assertFalse(token.enabled());
            assertFalse(token.matches(""));
            assertFalse(token.matches(TOKEN));
            assertEquals("MonitorToken[off]", token.toString());
        }
    }

    @Test
    void aShortTokenStopsTheStartUpWithoutSayingWhatItWas() {
        String shortToken = "only-twenty-chars-xx";
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> new MonitorToken(shortToken));
        assertTrue(e.getMessage().contains("at least 32 characters"), e.getMessage());
        assertFalse(e.getMessage().contains(shortToken));
        assertFalse(e.getMessage().contains(String.valueOf(shortToken.length())), "not even its length");
        // One short of the minimum is still too short; the minimum itself is enough.
        assertThrows(IllegalStateException.class, () -> new MonitorToken("x".repeat(31)));
        assertTrue(new MonitorToken("x".repeat(32)).enabled());
    }

    @Test
    void whitespaceIsRefusedBecauseHeadersLoseIt() {
        // A pasted trailing newline would be trimmed from the header and never match.
        assertThrows(IllegalStateException.class, () -> new MonitorToken(TOKEN + "\n"));
        assertThrows(IllegalStateException.class, () -> new MonitorToken(" " + TOKEN));
        assertThrows(IllegalStateException.class, () -> new MonitorToken("sentinel token with spaces 0123456789"));
    }

    @Test
    void onlyTheExactTokenMatches() {
        MonitorToken token = new MonitorToken(TOKEN);
        assertTrue(token.enabled());
        assertTrue(token.matches(TOKEN));
        assertFalse(token.matches(TOKEN.toUpperCase()));
        assertFalse(token.matches(TOKEN.substring(0, TOKEN.length() - 1)));
        assertFalse(token.matches(TOKEN + "x"));
        assertFalse(token.matches(TOKEN.substring(0, TOKEN.length() - 1) + "0"), "same length, last character off");
        assertFalse(token.matches(""));
        assertFalse(token.matches(null));
    }

    @Test
    void toStringNeverShowsTheToken() {
        MonitorToken token = new MonitorToken(TOKEN);
        assertEquals("MonitorToken[set]", token.toString());
    }

    @Test
    void refIsTheFirstSixteenHexOfAnHmacOverTheLowercaseValue() throws Exception {
        MonitorToken token = new MonitorToken(TOKEN);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(TOKEN.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String expected = "h:" + HexFormat.of().formatHex(
                mac.doFinal("someone@example.com".getBytes(StandardCharsets.UTF_8))).substring(0, 16);

        assertEquals(expected, token.ref("someone@example.com"));
        // The same person typing their address differently still groups together.
        assertEquals(expected, token.ref("Someone@Example.COM"));
        assertEquals(18, expected.length());
        assertFalse(token.ref("someone@example.com").contains("someone"));
        // Another key gives another reference, so the hash cannot be rebuilt without the token.
        assertNotEquals(expected, new MonitorToken("another-token-of-enough-length-0123456789").ref("someone@example.com"));
    }

    @Test
    void refRefusesToWorkWhileTheFeedIsOff() {
        assertThrows(IllegalStateException.class, () -> new MonitorToken("").ref("someone@example.com"));
    }
}
