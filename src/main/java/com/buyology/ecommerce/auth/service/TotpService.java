package com.buyology.ecommerce.auth.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import dev.samstevens.totp.code.CodeGenerator;
import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.HashingAlgorithm;
import dev.samstevens.totp.exceptions.CodeGenerationException;
import dev.samstevens.totp.qr.QrData;
import dev.samstevens.totp.qr.QrGenerator;
import dev.samstevens.totp.qr.ZxingPngQrGenerator;
import dev.samstevens.totp.secret.DefaultSecretGenerator;
import dev.samstevens.totp.secret.SecretGenerator;
import dev.samstevens.totp.time.SystemTimeProvider;
import dev.samstevens.totp.time.TimeProvider;
import dev.samstevens.totp.util.Utils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Thin wrapper around the TOTP (RFC 6238) primitives compatible with Google
 * Authenticator, Authy, 1Password, etc. Standard 6-digit / 30-second / SHA-1
 * codes. The login verifier tolerates ±1 time step to absorb clock skew.
 */
@Service
public class TotpService {

    private static final int DIGITS = 6;
    private static final int PERIOD_SECONDS = 30;
    /** Accept the current code plus one step on either side (clock drift tolerance). */
    private static final int ALLOWED_DRIFT_STEPS = 1;
    private static final HashingAlgorithm ALGORITHM = HashingAlgorithm.SHA1;

    private final String issuer;
    private final SecretGenerator secretGenerator = new DefaultSecretGenerator();
    private final QrGenerator qrGenerator = new ZxingPngQrGenerator();
    private final CodeGenerator codeGenerator = new DefaultCodeGenerator(ALGORITHM, DIGITS);
    private final TimeProvider timeProvider = new SystemTimeProvider();

    /** The name the authenticator app shows above the code. Changing it affects new enrolments only. */
    public TotpService(@Value("${mfa.issuer:Dithari Admin}") String issuer) {
        this.issuer = issuer;
    }

    /** Generate a fresh base32 TOTP secret for a new enrollment. */
    public String generateSecret() {
        return secretGenerator.generate();
    }

    /**
     * Renders a PNG QR code (otpauth:// URI) as a base64 {@code data:} URI that a
     * browser can place straight into an {@code <img src>}.
     */
    public String generateQrDataUri(String secret, String accountLabel) {
        QrData data = new QrData.Builder()
                .label(accountLabel)
                .secret(secret)
                .issuer(issuer)
                .algorithm(ALGORITHM)
                .digits(DIGITS)
                .period(PERIOD_SECONDS)
                .build();
        try {
            byte[] image = qrGenerator.generate(data);
            return Utils.getDataUriForImage(image, qrGenerator.getImageMimeType());
        } catch (Exception e) {
            throw new IllegalStateException("Failed to generate TOTP QR code", e);
        }
    }

    /**
     * The time step {@code code} is valid for, or null when it is not a currently-valid 6-digit TOTP for
     * {@code secret}. The step is what lets a caller refuse the same code twice: a code stays valid for
     * its whole window, so checking it alone would accept a replay.
     */
    public Long matchingStep(String secret, String code) {
        if (secret == null || code == null) return null;
        byte[] candidate = code.trim().getBytes(StandardCharsets.UTF_8);
        long currentStep = timeProvider.getTime() / PERIOD_SECONDS;
        try {
            for (long step = currentStep - ALLOWED_DRIFT_STEPS; step <= currentStep + ALLOWED_DRIFT_STEPS; step++) {
                byte[] expected = codeGenerator.generate(secret, step).getBytes(StandardCharsets.UTF_8);
                if (MessageDigest.isEqual(expected, candidate)) {
                    return step;
                }
            }
        } catch (CodeGenerationException e) {
            throw new IllegalStateException("Failed to generate TOTP code", e);
        }
        return null;
    }

    public String getIssuer() {
        return issuer;
    }
}
