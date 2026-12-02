package com.buyology.ecommerce.monitor;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;

/**
 * The shared secret Sentinel's collector presents to read the monitor feed ({@code MONITOR_TOKEN}).
 *
 * <p>Empty means the feed is off and nothing changes for anyone. Set, it must be at least 32 characters:
 * it is a bearer secret with no user, no expiry and no second factor, so its length is all that stands
 * against guessing. A short one stops the start-up rather than quietly running with a weak lock.
 *
 * <p>Nothing here ever logs or returns the token, nor anything worked out from it, and {@link #toString()}
 * says only whether it is set. The start-up error does not even give its length.
 */
public final class MonitorToken {

    static final int MIN_LENGTH = 32;

    private static final String HMAC = "HmacSHA256";

    // Compared as digests, so the comparison is constant time and takes the same time for any length.
    private final byte[] digest;
    // The key for entityRef hashes. Kept apart from the digest so neither can be had from the other.
    private final byte[] hmacKey;

    public MonitorToken(String configured) {
        if (configured == null || configured.isEmpty()) {
            this.digest = null;
            this.hmacKey = null;
            return;
        }
        // Whitespace is refused because servers trim it from header values, so a token pasted with a
        // trailing newline would never match and the feed would fail with nothing to say why.
        if (configured.length() < MIN_LENGTH || configured.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalStateException("MONITOR_TOKEN (app.monitor.token) must be at least " + MIN_LENGTH
                    + " characters with no spaces or line breaks. Leave it empty to keep the monitor feed off.");
        }
        byte[] bytes = configured.getBytes(StandardCharsets.UTF_8);
        this.digest = sha256(bytes);
        this.hmacKey = bytes;
    }

    /** Off when no token is configured: then the token filter does nothing and the feed answers 403. */
    public boolean enabled() {
        return digest != null;
    }

    /** Whether {@code presented} is the token, in constant time. Always false while the feed is off. */
    public boolean matches(String presented) {
        if (digest == null || presented == null || presented.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(digest, sha256(presented.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * {@code "h:"} plus the first 16 hex digits of HMAC-SHA256(token, lowercase value): stands in for
     * something a person typed, such as the email tried at a failed sign-in. The same address always gives
     * the same reference, so repeated attempts still group together, but the address itself never leaves.
     */
    public String ref(String typed) {
        if (hmacKey == null) {
            throw new IllegalStateException("The monitor feed is off");
        }
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(new SecretKeySpec(hmacKey, HMAC));
            byte[] hash = mac.doFinal(typed.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
            return "h:" + HexFormat.of().formatHex(hash, 0, 8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    @Override
    public String toString() {
        return enabled() ? "MonitorToken[set]" : "MonitorToken[off]";
    }

    private static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
