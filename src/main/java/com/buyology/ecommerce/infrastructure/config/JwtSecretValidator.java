package com.buyology.ecommerce.infrastructure.config;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;

/**
 * Fails application startup if the JWT signing secret is missing, too weak, or
 * matches the value that was previously committed to source control. This makes
 * it impossible to run with a public/guessable secret (which would let anyone
 * forge admin tokens).
 */
@Configuration
public class JwtSecretValidator {

    /**
     * SHA-256 (hex) of each retired secret, never the secret itself. The one that used to ship as a
     * default in application.properties sat here in plain text, which put it in every image and every
     * clone of HEAD. Its hash is enough to refuse it.
     */
    static final Set<String> RETIRED_SECRET_SHA256 = Set.of(
            "f65911e8c635725d31efe12007c38775b467f706a60113490337a6fcd5988b23");

    @Value("${jwt.secret:}")
    private String jwtSecret;

    @PostConstruct
    void validate() {
        if (jwtSecret == null || jwtSecret.isBlank()) {
            throw new IllegalStateException(
                    "JWT_SECRET is not set. Provide a strong, random secret of at least 32 characters.");
        }
        if (jwtSecret.length() < 32) {
            throw new IllegalStateException(
                    "JWT_SECRET is too short (" + jwtSecret.length() + " chars). Use at least 32 characters.");
        }
        if (isRetired(jwtSecret, RETIRED_SECRET_SHA256)) {
            throw new IllegalStateException(
                    "JWT_SECRET matches the previously committed (compromised) value. Rotate it immediately.");
        }
    }

    static boolean isRetired(String secret, Set<String> retiredHashes) {
        return retiredHashes.contains(sha256Hex(secret.trim()));
    }

    static String sha256Hex(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
