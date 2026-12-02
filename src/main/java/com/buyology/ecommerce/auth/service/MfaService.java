package com.buyology.ecommerce.auth.service;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.MfaCredential;
import com.buyology.ecommerce.auth.domain.MfaRecoveryCode;
import com.buyology.ecommerce.auth.domain.RefreshToken;
import com.buyology.ecommerce.auth.dto.MfaEnrollStartResponse;
import com.buyology.ecommerce.auth.dto.MfaStatusResponse;
import com.buyology.ecommerce.auth.dto.SignInResponse;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.repository.MfaCredentialRepository;
import com.buyology.ecommerce.auth.repository.MfaRecoveryCodeRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.common.audit.AuditService;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.utils.SecurityUtils;

/**
 * Orchestrates Google Authenticator (TOTP) two-factor auth for privileged
 * (admin/supplier) accounts.
 *
 * Login is gated in {@code AuthService.buildSigninResponse}: a privileged account
 * that has not enrolled gets an ENROLL challenge; one that has gets a LOGIN
 * challenge. The matching ticket is then redeemed here via
 * {@link #startEnrollment}/{@link #confirmEnrollment} or {@link #verifyLogin}.
 */
@Service
public class MfaService {

    private static final Logger log = LoggerFactory.getLogger(MfaService.class);

    private static final int RECOVERY_CODE_COUNT = 10;
    private static final int RECOVERY_CODE_LENGTH = 10; // chars, displayed as 5-5
    // Crockford-style alphabet: no 0/O/1/I/L ambiguity.
    private static final char[] RECOVERY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final String ALREADY_ENROLLED =
            "Two-factor authentication is already set up. Sign in with your authenticator, or ask an "
                    + "administrator to reset it.";
    private static final String TOO_MANY_WRONG_CODES = "Too many incorrect codes. Please try again later.";
    private static final String SECRET_UNREADABLE =
            "Your authenticator can no longer be checked. Sign in with one of your recovery codes, or ask a "
                    + "super admin to reset your two-factor authentication.";

    private final MfaCredentialRepository mfaCredentialRepository;
    private final MfaRecoveryCodeRepository mfaRecoveryCodeRepository;
    private final AuthCredentialRepository authCredentialRepository;
    private final MfaSecretCipher cipher;
    private final TotpService totpService;
    private final MfaTicketService ticketService;
    private final AuditService auditService;
    private final RefreshTokenRepository refreshTokenRepository;

    public MfaService(
            MfaCredentialRepository mfaCredentialRepository,
            MfaRecoveryCodeRepository mfaRecoveryCodeRepository,
            AuthCredentialRepository authCredentialRepository,
            MfaSecretCipher cipher,
            TotpService totpService,
            MfaTicketService ticketService,
            AuditService auditService,
            RefreshTokenRepository refreshTokenRepository) {
        this.mfaCredentialRepository = mfaCredentialRepository;
        this.mfaRecoveryCodeRepository = mfaRecoveryCodeRepository;
        this.authCredentialRepository = authCredentialRepository;
        this.cipher = cipher;
        this.totpService = totpService;
        this.ticketService = ticketService;
        this.auditService = auditService;
        this.refreshTokenRepository = refreshTokenRepository;
    }

    /** Outcome of a code verification that, on success, lets the caller issue tokens. */
    public record MfaResult(boolean success, HttpStatus errorStatus, String errorMessage,
                            UUID authCredentialId, List<String> recoveryCodes) {
        static MfaResult ok(UUID authCredentialId, List<String> recoveryCodes) {
            return new MfaResult(true, null, null, authCredentialId, recoveryCodes);
        }
        static MfaResult error(HttpStatus status, String message) {
            return new MfaResult(false, status, message, null, null);
        }
    }

    public boolean isEnabled(UUID userId) {
        return mfaCredentialRepository.findByUserId(userId)
                .map(c -> Boolean.TRUE.equals(c.getEnabled()))
                .orElse(false);
    }

    /**
     * Build the MFA challenge for a privileged account whose password was just
     * verified. Issues a single-use ticket and tells the client whether to enroll
     * or to verify an existing authenticator.
     */
    public SignInResponse buildChallenge(AuthCredentials credentials) {
        boolean enabled = isEnabled(credentials.getUserId());
        MfaTicketService.Purpose purpose = enabled
                ? MfaTicketService.Purpose.LOGIN
                : MfaTicketService.Purpose.ENROLL;
        String ticket = ticketService.issue(purpose, credentials.getId());
        return SignInResponse.mfaChallenge(!enabled, ticket);
    }

    // ── Enrollment ────────────────────────────────────────────────────────────

    @Transactional
    public ResponseEntity<ApiResponse<MfaEnrollStartResponse>> startEnrollment(String mfaToken) {
        MfaTicketService.Ticket ticket = ticketService.resolve(mfaToken, MfaTicketService.Purpose.ENROLL);
        if (ticket == null) {
            return ApiResponse.failure(HttpStatus.UNAUTHORIZED,
                    "Your enrollment session has expired. Please sign in again.");
        }

        AuthCredentials credentials = authCredentialRepository.findById(ticket.authCredentialId()).orElse(null);
        if (credentials == null) {
            return ApiResponse.failure(HttpStatus.UNAUTHORIZED, "Account not found");
        }

        MfaCredential mfa = mfaCredentialRepository.findByUserId(credentials.getUserId())
                .orElseGet(MfaCredential::new);

        // An ENROLL ticket outlives the enrolment it was issued for by up to ten minutes. Honouring it
        // here would let someone with the password replace a working authenticator with their own.
        // Losing a phone goes through a superadmin's reset, which deletes this row.
        if (Boolean.TRUE.equals(mfa.getEnabled())) {
            ticketService.invalidate(mfaToken);
            return ApiResponse.failure(HttpStatus.CONFLICT, ALREADY_ENROLLED);
        }

        // Generate a fresh secret each time start is called; it stays unconfirmed
        // (enabled=false) until a valid code is submitted.
        String secret = totpService.generateSecret();
        mfa.setUserId(credentials.getUserId());
        mfa.setSecretEncrypted(cipher.encrypt(secret));
        mfa.setEnabled(false);
        mfaCredentialRepository.save(mfa);

        String account = credentials.getEmail() != null ? credentials.getEmail() : credentials.getUserId().toString();
        String qr = totpService.generateQrDataUri(secret, account);

        return ApiResponse.success(
                new MfaEnrollStartResponse(qr, secret, totpService.getIssuer(), account),
                "Scan the QR code with Google Authenticator, then enter the 6-digit code to confirm.");
    }

    @Transactional
    public MfaResult confirmEnrollment(String mfaToken, String code) {
        MfaTicketService.Ticket ticket = ticketService.resolve(mfaToken, MfaTicketService.Purpose.ENROLL);
        if (ticket == null) {
            return MfaResult.error(HttpStatus.UNAUTHORIZED,
                    "Your enrollment session has expired. Please sign in again.");
        }

        AuthCredentials credentials = authCredentialRepository.findById(ticket.authCredentialId()).orElse(null);
        if (credentials == null) {
            return MfaResult.error(HttpStatus.UNAUTHORIZED, "Account not found");
        }

        MfaCredential mfa = mfaCredentialRepository.findByUserId(credentials.getUserId()).orElse(null);
        if (mfa == null) {
            return MfaResult.error(HttpStatus.BAD_REQUEST,
                    "Enrollment has not been started. Please restart setup.");
        }

        if (Boolean.TRUE.equals(mfa.getEnabled())) {
            ticketService.invalidate(mfaToken);
            return MfaResult.error(HttpStatus.CONFLICT, ALREADY_ENROLLED);
        }

        if (ticketService.isAccountLocked(credentials.getId())) {
            return MfaResult.error(HttpStatus.TOO_MANY_REQUESTS, TOO_MANY_WRONG_CODES);
        }

        if (!consumeCode(mfa, code)) {
            int remaining = ticketService.recordFailedAttempt(mfaToken);
            ticketService.recordAccountFailure(credentials.getId());
            return MfaResult.error(HttpStatus.UNAUTHORIZED, invalidCodeMessage(remaining));
        }

        mfa.setEnabled(true);
        mfa.setConfirmedAt(Instant.now());
        mfaCredentialRepository.save(mfa);

        List<String> recoveryCodes = regenerateCodes(credentials.getUserId());
        ticketService.invalidate(mfaToken);
        ticketService.clearAccountFailures(credentials.getId());
        auditService.logSuccess("MFA_ENROLL", "Users", credentials.getUserId().toString());
        log.info("2FA enrolled for user {}", credentials.getUserId());

        return MfaResult.ok(credentials.getId(), recoveryCodes);
    }

    // ── Login verification ──────────────────────────────────────────────────

    @Transactional
    public MfaResult verifyLogin(String mfaToken, String code) {
        MfaTicketService.Ticket ticket = ticketService.resolve(mfaToken, MfaTicketService.Purpose.LOGIN);
        if (ticket == null) {
            return MfaResult.error(HttpStatus.UNAUTHORIZED,
                    "Your sign-in session has expired. Please sign in again.");
        }

        AuthCredentials credentials = authCredentialRepository.findById(ticket.authCredentialId()).orElse(null);
        if (credentials == null) {
            return MfaResult.error(HttpStatus.UNAUTHORIZED, "Account not found");
        }

        MfaCredential mfa = mfaCredentialRepository.findByUserId(credentials.getUserId()).orElse(null);
        if (mfa == null || !Boolean.TRUE.equals(mfa.getEnabled())) {
            return MfaResult.error(HttpStatus.BAD_REQUEST, "Two-factor authentication is not set up for this account.");
        }

        if (ticketService.isAccountLocked(credentials.getId())) {
            return MfaResult.error(HttpStatus.TOO_MANY_REQUESTS, TOO_MANY_WRONG_CODES);
        }

        String normalized = code == null ? "" : code.trim().replace("-", "").replace(" ", "").toUpperCase();

        boolean ok;
        if (normalized.matches("\\d{6}")) {
            // The key the secret was written under is gone (MFA_SECRET_ENCRYPTION_KEY changed). Not a
            // wrong code, so it costs no attempt; recovery codes are hashes and still work.
            if (!readable(mfa)) {
                return MfaResult.error(HttpStatus.CONFLICT, SECRET_UNREADABLE);
            }
            ok = consumeCode(mfa, normalized);
        } else {
            ok = consumeRecoveryCode(credentials.getUserId(), normalized);
        }

        if (!ok) {
            int remaining = ticketService.recordFailedAttempt(mfaToken);
            ticketService.recordAccountFailure(credentials.getId());
            auditService.logFailure("MFA_VERIFY", "Users", credentials.getUserId().toString(), "invalid_code");
            return MfaResult.error(HttpStatus.UNAUTHORIZED, invalidCodeMessage(remaining));
        }

        ticketService.invalidate(mfaToken);
        ticketService.clearAccountFailures(credentials.getId());
        auditService.logSuccess("MFA_VERIFY", "Users", credentials.getUserId().toString());
        return MfaResult.ok(credentials.getId(), null);
    }

    // ── Settings (authenticated user) ─────────────────────────────────────────

    public ResponseEntity<ApiResponse<MfaStatusResponse>> status(UUID userId) {
        Optional<MfaCredential> mfa = mfaCredentialRepository.findByUserId(userId);
        boolean enabled = mfa.map(c -> Boolean.TRUE.equals(c.getEnabled())).orElse(false);
        Instant enrolledAt = mfa.map(MfaCredential::getConfirmedAt).orElse(null);
        Integer unused = null;
        if (enabled) {
            unused = (int) mfaRecoveryCodeRepository.findByUserId(userId).stream()
                    .filter(c -> !Boolean.TRUE.equals(c.getUsed())).count();
        }
        return ApiResponse.success(new MfaStatusResponse(enabled, enrolledAt, unused), "OK");
    }

    /** Regenerate recovery codes for the authenticated user; requires a valid current TOTP code. */
    @Transactional
    public ResponseEntity<ApiResponse<List<String>>> regenerateRecoveryCodes(UUID userId, String code) {
        MfaCredential mfa = mfaCredentialRepository.findByUserId(userId).orElse(null);
        if (mfa == null || !Boolean.TRUE.equals(mfa.getEnabled())) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Two-factor authentication is not enabled.");
        }
        // A hit here hands over fresh recovery codes, so it counts against the same limit as a sign-in.
        List<UUID> logins = authCredentialRepository.findByUserId(userId).stream()
                .map(AuthCredentials::getId)
                .toList();
        if (logins.stream().anyMatch(ticketService::isAccountLocked)) {
            return ApiResponse.failure(HttpStatus.TOO_MANY_REQUESTS, TOO_MANY_WRONG_CODES);
        }
        if (!readable(mfa)) {
            return ApiResponse.failure(HttpStatus.CONFLICT, SECRET_UNREADABLE);
        }
        if (!consumeCode(mfa, code)) {
            logins.forEach(ticketService::recordAccountFailure);
            return ApiResponse.failure(HttpStatus.UNAUTHORIZED, "Invalid authenticator code.");
        }
        logins.forEach(ticketService::clearAccountFailures);
        List<String> codes = regenerateCodes(userId);
        auditService.logSuccess("MFA_RECOVERY_REGEN", "Users", userId.toString());
        return ApiResponse.success(codes, "New recovery codes generated. Save them somewhere safe.");
    }

    /**
     * SUPERADMIN-only: wipe a user's 2FA so they must re-enroll on next login (lost-device recovery).
     *
     * <p>It also ends every session the user has, as a password reset does. A reset follows a lost or
     * stolen phone, and whoever holds a session from before it should not keep it while the account
     * has no second factor; the user signs in again and sets up the new phone straight away.
     */
    @Transactional
    public ResponseEntity<ApiResponse<String>> resetForUser(UUID targetUserId) {
        mfaRecoveryCodeRepository.deleteByUserId(targetUserId);
        int removed = mfaCredentialRepository.deleteByUserId(targetUserId);
        if (removed > 0) {
            Instant now = Instant.now();
            for (AuthCredentials login : authCredentialRepository.findByUserId(targetUserId)) {
                // The version ends access tokens already issued; the revoke ends the refresh tokens.
                login.setTokenVersion(login.getTokenVersion() + 1);
                authCredentialRepository.save(login);
                refreshTokenRepository.revokeSessions(login, RefreshToken.RevokeReason.ADMIN_ACTION, now);
            }
        }
        auditService.log("MFA_RESET", "Users", targetUserId.toString(), "SUCCESS",
                "reset_by=" + safeCurrentUser());
        log.warn("2FA reset for user {} by {}", targetUserId, safeCurrentUser());
        return ApiResponse.success(null,
                removed > 0 ? "Two-factor authentication has been reset and the user's sessions ended. They "
                                    + "set up their authenticator again on their next sign-in."
                            : "This user did not have two-factor authentication configured.");
    }

    // ── Internals ─────────────────────────────────────────────────────────────

    /**
     * Checks a TOTP code and spends its time step, so anyone who saw the code cannot use it again in
     * the seconds it stays valid. Someone typing the same code twice waits for the next one.
     */
    private boolean consumeCode(MfaCredential mfa, String code) {
        String secret = cipher.decrypt(mfa.getSecretEncrypted());
        Long step = totpService.matchingStep(secret, code);
        if (step == null || mfaCredentialRepository.claimTimeStep(mfa.getId(), step) == 0) {
            return false;
        }
        // The claim is a bulk update, so the entity has not seen it, and saving the entity afterwards
        // would otherwise write the old value back over it.
        mfa.setLastUsedStep(step);
        // Written under the JWT-derived key before MFA_SECRET_ENCRYPTION_KEY was set: move it to the
        // dedicated key now, so a later JWT secret rotation cannot strand it.
        if (cipher.isLegacy(mfa.getSecretEncrypted())) {
            mfa.setSecretEncrypted(cipher.encrypt(secret));
            mfaCredentialRepository.save(mfa);
            log.info("2FA secret of user {} moved to the dedicated encryption key", mfa.getUserId());
        }
        return true;
    }

    /** Whether the stored secret still opens with a configured key. */
    private boolean readable(MfaCredential mfa) {
        try {
            cipher.decrypt(mfa.getSecretEncrypted());
            return true;
        } catch (IllegalStateException e) {
            log.error("2FA secret of user {} cannot be decrypted with MFA_SECRET_ENCRYPTION_KEY or the JWT "
                    + "secret; it needs a superadmin reset or a recovery code", mfa.getUserId());
            return false;
        }
    }

    private List<String> regenerateCodes(UUID userId) {
        mfaRecoveryCodeRepository.deleteByUserId(userId);
        List<String> plaintext = new ArrayList<>(RECOVERY_CODE_COUNT);
        List<MfaRecoveryCode> entities = new ArrayList<>(RECOVERY_CODE_COUNT);
        for (int i = 0; i < RECOVERY_CODE_COUNT; i++) {
            String raw = randomRecoveryCode();
            plaintext.add(formatRecoveryCode(raw));
            entities.add(new MfaRecoveryCode(userId, SecurityUtils.sha256Hex(raw)));
        }
        mfaRecoveryCodeRepository.saveAll(entities);
        return plaintext;
    }

    private boolean consumeRecoveryCode(UUID userId, String normalized) {
        String hash = SecurityUtils.sha256Hex(normalized);
        Optional<MfaRecoveryCode> match =
                mfaRecoveryCodeRepository.findByUserIdAndCodeHashAndUsedFalse(userId, hash);
        if (match.isEmpty()) return false;
        return mfaRecoveryCodeRepository.claim(match.get().getId(), Instant.now()) == 1;
    }

    private static String randomRecoveryCode() {
        StringBuilder sb = new StringBuilder(RECOVERY_CODE_LENGTH);
        for (int i = 0; i < RECOVERY_CODE_LENGTH; i++) {
            sb.append(RECOVERY_ALPHABET[SECURE_RANDOM.nextInt(RECOVERY_ALPHABET.length)]);
        }
        return sb.toString();
    }

    private static String formatRecoveryCode(String raw) {
        int mid = raw.length() / 2;
        return raw.substring(0, mid) + "-" + raw.substring(mid);
    }

    private static String invalidCodeMessage(int remaining) {
        if (remaining <= 0) {
            return "Too many incorrect codes. Please sign in again.";
        }
        return "Invalid code. " + remaining + " attempt(s) remaining.";
    }

    private static String safeCurrentUser() {
        UUID id = SecurityUtils.currentUserIdOrNull();
        return id == null ? "system" : id.toString();
    }
}
