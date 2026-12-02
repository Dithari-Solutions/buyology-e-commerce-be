package com.buyology.ecommerce.infrastructure.config;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Ensures the app refuses to boot with a missing/weak/compromised JWT secret. */
class JwtSecretValidatorTest {

    private JwtSecretValidator withSecret(String secret) {
        JwtSecretValidator v = new JwtSecretValidator();
        ReflectionTestUtils.setField(v, "jwtSecret", secret);
        return v;
    }

    @Test
    void rejectsBlankSecret() {
        assertThrows(IllegalStateException.class, () -> withSecret("").validate());
        assertThrows(IllegalStateException.class, () -> withSecret(null).validate());
    }

    @Test
    void rejectsTooShortSecret() {
        assertThrows(IllegalStateException.class, () -> withSecret("short-secret").validate());
    }

    @Test
    void rejectsARetiredSecretByItsHashEvenWithSpacesAround() {
        // The retired value itself is not in the repository any more, only its hash. A stand-in shows
        // the comparison works, including the trim.
        String standIn = "a-retired-secret-that-somebody-committed-0123456789";
        Set<String> retired = Set.of(JwtSecretValidator.sha256Hex(standIn));

        assertTrue(JwtSecretValidator.isRetired(standIn, retired));
        assertTrue(JwtSecretValidator.isRetired("  " + standIn + "  ", retired));
        assertFalse(JwtSecretValidator.isRetired(standIn + "x", retired));
    }

    @Test
    void theRetiredListHoldsHashesNotSecrets() {
        assertFalse(JwtSecretValidator.RETIRED_SECRET_SHA256.isEmpty());
        JwtSecretValidator.RETIRED_SECRET_SHA256.forEach(hash ->
                assertTrue(hash.matches("[0-9a-f]{64}"), "a SHA-256 in hex, never the secret itself"));
    }

    @Test
    void acceptsAStrongSecret() {
        assertDoesNotThrow(() -> withSecret("a-fresh-strong-random-secret-of-good-length-123456").validate());
    }
}
