package com.buyology.ecommerce.auth.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Two-factor sign-in does not start on a missing, short or JWT-derived key, and moving to a dedicated key
 * locks nobody out.
 */
class MfaSecretCipherTest {

    private static final String JWT = "jwt-signing-secret-0123456789-0123456789-0123456789";
    private static final String MFA_KEY = "mfa-encryption-key-abcdefghijklmnopqrstuvwxyz-0123";

    @Test
    void withTwoFactorOnAnEmptyKeyStopsTheStartUp() {
        // Compose hands a missing secret over as an empty string, so the old ${...:${JWT_SECRET}}
        // fallback never applied and the cipher fell back to the JWT secret on its own.
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> new MfaSecretCipher("", JWT, true));
        assertTrue(refused.getMessage().contains("MFA_SECRET_ENCRYPTION_KEY"), refused.getMessage());
        assertThrows(IllegalStateException.class, () -> new MfaSecretCipher("   ", JWT, true));
        assertThrows(IllegalStateException.class, () -> new MfaSecretCipher(null, JWT, true));
    }

    @Test
    void withTwoFactorOnAShortKeyOrTheJwtSecretStopsTheStartUp() {
        assertThrows(IllegalStateException.class, () -> new MfaSecretCipher("short-key", JWT, true));
        IllegalStateException same = assertThrows(IllegalStateException.class,
                () -> new MfaSecretCipher(JWT, JWT, true));
        assertFalse(same.getMessage().contains(JWT), "the message never repeats the value");
    }

    @Test
    void withTwoFactorOnADedicatedKeyStartsAndRoundTrips() {
        MfaSecretCipher cipher = new MfaSecretCipher(MFA_KEY, JWT, true);

        String stored = cipher.encrypt("JBSWY3DPEHPK3PXP");
        assertNotEquals("JBSWY3DPEHPK3PXP", stored);
        assertEquals("JBSWY3DPEHPK3PXP", cipher.decrypt(stored));
        assertFalse(cipher.isLegacy(stored));
    }

    @Test
    void withTwoFactorOffTheJwtSecretStillWorksAsBefore() {
        MfaSecretCipher cipher = new MfaSecretCipher("", JWT, false);

        assertEquals("JBSWY3DPEHPK3PXP", cipher.decrypt(cipher.encrypt("JBSWY3DPEHPK3PXP")));
    }

    @Test
    void aSecretWrittenUnderTheJwtSecretIsStillReadAfterTheDedicatedKeyIsSet() {
        String old = new MfaSecretCipher("", JWT, false).encrypt("JBSWY3DPEHPK3PXP");

        MfaSecretCipher now = new MfaSecretCipher(MFA_KEY, JWT, true);

        assertEquals("JBSWY3DPEHPK3PXP", now.decrypt(old));
        assertTrue(now.isLegacy(old), "it is moved to the dedicated key on its next good code");
        assertFalse(now.isLegacy(now.encrypt("JBSWY3DPEHPK3PXP")));
    }

    @Test
    void aSecretUnderAKeyThatIsGoneCannotBeRead() {
        String foreign = new MfaSecretCipher("another-key-that-was-replaced-0123456789", JWT, true)
                .encrypt("JBSWY3DPEHPK3PXP");
        MfaSecretCipher now = new MfaSecretCipher(MFA_KEY, JWT, true);

        assertThrows(IllegalStateException.class, () -> now.decrypt(foreign));
        assertFalse(now.isLegacy(foreign));
        assertThrows(IllegalStateException.class, () -> now.decrypt("not-base64-at-all!"));
    }
}
