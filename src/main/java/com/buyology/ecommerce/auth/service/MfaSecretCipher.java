package com.buyology.ecommerce.auth.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Encrypts/decrypts TOTP shared secrets at rest with AES-256-GCM.
 *
 * The secret cannot be hashed (the server must reproduce one-time codes), so it
 * is encrypted instead. The 256-bit AES key is derived (SHA-256) from
 * {@code mfa.secret-encryption-key} (MFA_SECRET_ENCRYPTION_KEY).
 *
 * <p>With two-factor sign-in on, that key must be set, at least {@value #MIN_KEY_LENGTH} characters, and
 * different from JWT_SECRET, or the app refuses to start. It used to fall back to JWT_SECRET whenever it
 * was blank, and compose passes a missing secret as an empty string, so production would have encrypted
 * every authenticator under the JWT secret: rotating that secret, which the security review asks for,
 * would then have locked every admin out at once.
 *
 * <p>With two-factor sign-in off and no key set, the JWT secret is still used, as before, so nothing
 * changes for a deployment that never turned it on. Once a dedicated key is set, a row written under the
 * JWT-derived key is still read ({@link #isLegacy}), and MfaService re-encrypts it under the dedicated key
 * on its next successful code, so switching keys locks nobody out.
 *
 * Wire format (base64): [12-byte IV][GCM ciphertext+tag].
 */
@Component
public class MfaSecretCipher {

    static final int MIN_KEY_LENGTH = 32;

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_LENGTH = 12;            // 96-bit nonce (GCM standard)
    private static final int GCM_TAG_BITS = 128;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final SecretKeySpec keySpec;
    // The JWT-derived key, kept only to read rows written before a dedicated key was set. Null when the
    // current key IS the JWT-derived one, or there is no JWT secret.
    private final SecretKeySpec legacyKeySpec;

    public MfaSecretCipher(
            @Value("${mfa.secret-encryption-key:}") String mfaKey,
            @Value("${jwt.secret:}") String jwtSecret,
            @Value("${mfa.enabled:true}") boolean mfaEnabled) {
        boolean dedicated = mfaKey != null && !mfaKey.isBlank();
        boolean hasJwtSecret = jwtSecret != null && !jwtSecret.isBlank();
        if (mfaEnabled) {
            requireUsableKey(mfaKey, jwtSecret);
        }
        String keyMaterial = dedicated ? mfaKey : jwtSecret;
        if (keyMaterial == null || keyMaterial.isBlank()) {
            throw new IllegalStateException(
                    "MFA secret encryption key is not configured. Set MFA_SECRET_ENCRYPTION_KEY "
                    + "(at least " + MIN_KEY_LENGTH + " random characters, for example the output of "
                    + "'openssl rand -base64 48').");
        }
        this.keySpec = aesKey(keyMaterial);
        this.legacyKeySpec = dedicated && hasJwtSecret && !mfaKey.equals(jwtSecret) ? aesKey(jwtSecret) : null;
    }

    /**
     * The checks that decide whether two-factor sign-in may start. The messages say what to set, never
     * the value, nor its length.
     */
    static void requireUsableKey(String mfaKey, String jwtSecret) {
        String howTo = " Generate one with 'openssl rand -base64 48', store it as the GitHub secret "
                + "MFA_SECRET_ENCRYPTION_KEY, and keep it: changing it later means every admin re-enrols.";
        if (mfaKey == null || mfaKey.isBlank()) {
            throw new IllegalStateException("MFA_ENABLED=true needs MFA_SECRET_ENCRYPTION_KEY, which is empty. "
                    + "Two-factor sign-in will not start on the JWT secret, because rotating that would lock "
                    + "every admin out." + howTo);
        }
        if (mfaKey.length() < MIN_KEY_LENGTH) {
            throw new IllegalStateException("MFA_SECRET_ENCRYPTION_KEY is too short: use at least "
                    + MIN_KEY_LENGTH + " characters." + howTo);
        }
        if (mfaKey.equals(jwtSecret)) {
            throw new IllegalStateException("MFA_SECRET_ENCRYPTION_KEY must not be the same value as JWT_SECRET, "
                    + "or rotating the JWT secret would lock every admin out." + howTo);
        }
    }

    public String encrypt(String plaintext) {
        try {
            byte[] iv = new byte[IV_LENGTH];
            SECURE_RANDOM.nextBytes(iv);

            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));

            byte[] combined = new byte[iv.length + ciphertext.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ciphertext, 0, combined, iv.length, ciphertext.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to encrypt MFA secret", e);
        }
    }

    /**
     * Decrypts with the current key, or else with the legacy JWT-derived one. Throws
     * {@link IllegalStateException} when neither opens it: the key it was written under is gone.
     */
    public String decrypt(String encoded) {
        try {
            return decryptWith(keySpec, encoded);
        } catch (Exception e) {
            if (legacyKeySpec != null) {
                try {
                    return decryptWith(legacyKeySpec, encoded);
                } catch (Exception ignored) {
                    // Fall through to the error below: neither key opens it.
                }
            }
            throw new IllegalStateException("Failed to decrypt MFA secret", e);
        }
    }

    /** Whether this value opens only with the legacy key, so it should be re-encrypted under the current one. */
    public boolean isLegacy(String encoded) {
        if (legacyKeySpec == null || encoded == null) {
            return false;
        }
        try {
            decryptWith(keySpec, encoded);
            return false;
        } catch (Exception e) {
            try {
                decryptWith(legacyKeySpec, encoded);
                return true;
            } catch (Exception ignored) {
                return false;
            }
        }
    }

    private static String decryptWith(SecretKeySpec key, String encoded) throws Exception {
        byte[] combined = Base64.getDecoder().decode(encoded);
        byte[] iv = new byte[IV_LENGTH];
        System.arraycopy(combined, 0, iv, 0, IV_LENGTH);
        byte[] ciphertext = new byte[combined.length - IV_LENGTH];
        System.arraycopy(combined, IV_LENGTH, ciphertext, 0, ciphertext.length);

        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
        return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
    }

    private static SecretKeySpec aesKey(String material) {
        return new SecretKeySpec(sha256(material), "AES");
    }

    private static byte[] sha256(String input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
