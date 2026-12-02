package com.buyology.ecommerce.distributor.payment.service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Checks Stripe's {@code Stripe-Signature} header the way Stripe's own libraries do: HMAC-SHA256 with the
 * endpoint's signing secret over {@code <t>.<raw body>}, compared in constant time with each {@code v1}
 * value, and the timestamp within the tolerance (5 minutes) so a captured delivery cannot be replayed
 * later. The body must be the exact bytes received: re-serialised JSON would not match.
 */
public final class StripeSignatureVerifier {

    public enum Result { VALID, MISSING, MALFORMED, BAD_SIGNATURE, STALE }

    private StripeSignatureVerifier() {
    }

    public static Result verify(byte[] payload, String header, String secret, long toleranceSeconds, long nowEpochSeconds) {
        if (header == null || header.isBlank() || payload == null) return Result.MISSING;
        if (secret == null || secret.isBlank()) return Result.BAD_SIGNATURE;
        Long timestamp = null;
        List<String> signatures = new ArrayList<>();
        for (String part : header.split(",")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String key = part.substring(0, eq).trim();
            String value = part.substring(eq + 1).trim();
            if ("t".equals(key)) {
                try {
                    timestamp = Long.parseLong(value);
                } catch (NumberFormatException e) {
                    return Result.MALFORMED;
                }
            } else if ("v1".equals(key) && !value.isEmpty()) {
                signatures.add(value);
            }
        }
        if (timestamp == null || signatures.isEmpty()) return Result.MALFORMED;

        byte[] expected = HexFormat.of().formatHex(hmac(secret, timestamp, payload)).getBytes(StandardCharsets.US_ASCII);
        boolean matched = false;
        for (String signature : signatures) {
            // Every candidate is compared, in constant time, so timing says nothing about which part was wrong.
            if (MessageDigest.isEqual(expected, signature.toLowerCase().getBytes(StandardCharsets.US_ASCII))) matched = true;
        }
        if (!matched) return Result.BAD_SIGNATURE;
        if (Math.abs(nowEpochSeconds - timestamp) > toleranceSeconds) return Result.STALE;
        return Result.VALID;
    }

    /** The header Stripe would send for this body at this time (for tests and local replays). */
    public static String header(byte[] payload, String secret, long timestamp) {
        return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(hmac(secret, timestamp, payload));
    }

    private static byte[] hmac(String secret, long timestamp, byte[] payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(payload);
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }
}
