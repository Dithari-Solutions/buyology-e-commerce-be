package com.buyology.ecommerce.auth.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.MfaCredential;
import com.buyology.ecommerce.auth.domain.RefreshToken.RevokeReason;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.repository.MfaCredentialRepository;
import com.buyology.ecommerce.auth.repository.MfaRecoveryCodeRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.common.audit.AuditService;
import dev.samstevens.totp.code.DefaultCodeGenerator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * What happens to enrolled authenticators when MFA_SECRET_ENCRYPTION_KEY is set or changed, and what a
 * superadmin's reset ends. The cipher is the real one.
 */
class MfaKeyChangeTest {

    private static final String TICKET = "ticket";
    private static final long PERIOD_SECONDS = 30;
    private static final String JWT = "jwt-signing-secret-0123456789-0123456789-0123456789";
    private static final String MFA_KEY = "mfa-encryption-key-abcdefghijklmnopqrstuvwxyz-0123";

    private final MfaCredentialRepository mfaRepository = mock(MfaCredentialRepository.class);
    private final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
    private final MfaTicketService tickets = mock(MfaTicketService.class);
    private final MfaRecoveryCodeRepository recoveryCodes = mock(MfaRecoveryCodeRepository.class);
    private final RefreshTokenRepository refreshTokens = mock(RefreshTokenRepository.class);
    private final TotpService totp = new TotpService("Dithari Admin");
    private final MfaSecretCipher cipher = new MfaSecretCipher(MFA_KEY, JWT, true);
    private final MfaService service = new MfaService(mfaRepository, recoveryCodes, credentials, cipher, totp,
            tickets, mock(AuditService.class), refreshTokens);

    private final UUID userId = UUID.randomUUID();
    private final AuthCredentials login = new AuthCredentials();
    private final String secret = totp.generateSecret();
    private final MfaCredential mfa = new MfaCredential();
    private final AtomicLong lastUsedStep = new AtomicLong(Long.MIN_VALUE);

    @BeforeEach
    void anEnrolledAccount() {
        login.setId(UUID.randomUUID());
        login.setUserId(userId);
        ReflectionTestUtils.setField(mfa, "id", UUID.randomUUID());
        mfa.setUserId(userId);
        mfa.setEnabled(true);
        when(credentials.findById(login.getId())).thenReturn(Optional.of(login));
        when(credentials.findByUserId(userId)).thenReturn(List.of(login));
        when(mfaRepository.findByUserId(userId)).thenReturn(Optional.of(mfa));
        when(mfaRepository.claimTimeStep(any(), anyLong())).thenAnswer(call -> {
            long step = call.getArgument(1);
            return lastUsedStep.getAndUpdate(last -> Math.max(last, step)) < step ? 1 : 0;
        });
        when(tickets.resolve(TICKET, MfaTicketService.Purpose.LOGIN))
                .thenReturn(new MfaTicketService.Ticket(MfaTicketService.Purpose.LOGIN, login.getId()));
    }

    private static String code(String secret) throws Exception {
        long intoStep = System.currentTimeMillis() % (PERIOD_SECONDS * 1000);
        if (intoStep > PERIOD_SECONDS * 1000 - 2000) {
            Thread.sleep(2500);
        }
        return new DefaultCodeGenerator().generate(secret, System.currentTimeMillis() / 1000 / PERIOD_SECONDS);
    }

    @Test
    void anAuthenticatorEnrolledUnderTheJwtSecretStillWorksAndMovesToTheDedicatedKey() throws Exception {
        String underJwt = new MfaSecretCipher("", JWT, false).encrypt(secret);
        mfa.setSecretEncrypted(underJwt);

        var result = service.verifyLogin(TICKET, code(secret));

        assertTrue(result.success(), String.valueOf(result.errorMessage()));
        assertNotEquals(underJwt, mfa.getSecretEncrypted(), "re-encrypted");
        assertFalse(cipher.isLegacy(mfa.getSecretEncrypted()));
        assertEquals(secret, new MfaSecretCipher(MFA_KEY, "a-rotated-jwt-secret-0123456789-0123456789", true)
                .decrypt(mfa.getSecretEncrypted()), "readable after JWT_SECRET is rotated");
        verify(mfaRepository).save(mfa);
    }

    @Test
    void anAuthenticatorUnderAKeyThatIsGoneGetsAClearAnswerNotAFailedAttempt() throws Exception {
        mfa.setSecretEncrypted(new MfaSecretCipher("a-key-that-was-replaced-0123456789-abc", JWT, true).encrypt(secret));

        var result = service.verifyLogin(TICKET, code(secret));

        assertFalse(result.success());
        assertEquals(409, result.errorStatus().value());
        assertTrue(result.errorMessage().contains("recovery codes"), result.errorMessage());
        verify(tickets, never()).recordFailedAttempt(any());
        verify(tickets, never()).recordAccountFailure(any());
    }

    @Test
    void aSuperadminResetEndsEverySessionOfThatAccount() {
        when(mfaRepository.deleteByUserId(userId)).thenReturn(1);
        login.setTokenVersion(3);

        assertEquals(200, service.resetForUser(userId).getStatusCode().value());

        verify(recoveryCodes).deleteByUserId(userId);
        assertEquals(4, login.getTokenVersion(), "access tokens already issued stop working");
        verify(credentials).save(login);
        verify(refreshTokens).revokeSessions(eq(login), eq(RevokeReason.ADMIN_ACTION), any(Instant.class));
    }

    @Test
    void aResetOfAnAccountWithoutTwoFactorEndsNothing() {
        when(mfaRepository.deleteByUserId(userId)).thenReturn(0);

        service.resetForUser(userId);

        verify(refreshTokens, never()).revokeSessions(any(), any(), any());
        verify(credentials, never()).save(any());
    }
}
