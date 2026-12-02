package com.buyology.ecommerce.auth.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.MfaCredential;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.repository.MfaCredentialRepository;
import com.buyology.ecommerce.auth.repository.MfaRecoveryCodeRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.common.audit.AuditService;
import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.exceptions.CodeGenerationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * The gaps to close before two-factor sign-in is switched on.
 *
 * <p>Unreachable while {@code mfa.enabled} is false. Once on, someone holding only a password and an old
 * ticket could have replaced a victim's authenticator, or kept guessing codes with a fresh ticket from
 * each correct password. The TOTP codes here are real, generated from a real secret for the current time.
 */
class MfaHardeningTest {

    private static final String TICKET = "ticket";
    private static final long PERIOD_SECONDS = 30;

    private final MfaCredentialRepository mfaRepository = mock(MfaCredentialRepository.class);
    private final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
    private final MfaSecretCipher cipher = mock(MfaSecretCipher.class);
    private final MfaTicketService tickets = mock(MfaTicketService.class);
    private final TotpService totp = new TotpService("Dithari Admin");
    private final MfaRecoveryCodeRepository recoveryCodes = mock(MfaRecoveryCodeRepository.class);
    private final MfaService service = new MfaService(mfaRepository, recoveryCodes, credentials, cipher, totp,
            tickets, mock(AuditService.class), mock(RefreshTokenRepository.class));

    private final UUID userId = UUID.randomUUID();
    private final UUID credentialId = UUID.randomUUID();
    private final AuthCredentials login = new AuthCredentials();
    private final String secret = totp.generateSecret();
    private final MfaCredential mfa = new MfaCredential();

    /** The last_used_step column, with the claim's own rule. */
    private final AtomicLong lastUsedStep = new AtomicLong(Long.MIN_VALUE);

    @BeforeEach
    void anEnrolledAccount() {
        login.setId(credentialId);
        login.setUserId(userId);
        login.setEmail("admin@example.com");
        ReflectionTestUtils.setField(mfa, "id", UUID.randomUUID());
        mfa.setUserId(userId);
        mfa.setSecretEncrypted("enrolled-secret");
        mfa.setEnabled(true);
        when(credentials.findById(credentialId)).thenReturn(Optional.of(login));
        when(credentials.findByUserId(userId)).thenReturn(List.of(login));
        when(mfaRepository.findByUserId(userId)).thenReturn(Optional.of(mfa));
        when(cipher.decrypt("enrolled-secret")).thenReturn(secret);
        when(cipher.encrypt(anyString())).thenAnswer(call -> "enc:" + call.getArgument(0));
        when(mfaRepository.claimTimeStep(any(), anyLong())).thenAnswer(call -> {
            long step = call.getArgument(1);
            return lastUsedStep.getAndUpdate(last -> Math.max(last, step)) < step ? 1 : 0;
        });
        when(tickets.resolve(TICKET, MfaTicketService.Purpose.ENROLL))
                .thenReturn(new MfaTicketService.Ticket(MfaTicketService.Purpose.ENROLL, credentialId));
        when(tickets.resolve(TICKET, MfaTicketService.Purpose.LOGIN))
                .thenReturn(new MfaTicketService.Ticket(MfaTicketService.Purpose.LOGIN, credentialId));
    }

    private String codeFor(long step) throws CodeGenerationException {
        return new DefaultCodeGenerator().generate(secret, step);
    }

    /** The current step, with enough of it left that a test cannot run over into the next one. */
    private static long currentStep() throws InterruptedException {
        long intoStep = System.currentTimeMillis() % (PERIOD_SECONDS * 1000);
        if (intoStep > PERIOD_SECONDS * 1000 - 2000) {
            Thread.sleep(2500);
        }
        return System.currentTimeMillis() / 1000 / PERIOD_SECONDS;
    }

    private String aValidCode() throws CodeGenerationException, InterruptedException {
        return codeFor(currentStep());
    }

    // ── Enrollment ───────────────────────────────────────────────────────────────────────────────

    @Test
    void aLeftoverEnrollTicketCannotReplaceAnEnabledAuthenticator() {
        assertEquals(409, service.startEnrollment(TICKET).getStatusCode().value());

        assertEquals("enrolled-secret", mfa.getSecretEncrypted());
        assertTrue(mfa.getEnabled());
        verify(mfaRepository, never()).save(any());
        verify(tickets).invalidate(TICKET);
    }

    @Test
    void aLeftoverEnrollTicketCannotConfirmEither() throws Exception {
        var result = service.confirmEnrollment(TICKET, aValidCode());

        assertFalse(result.success());
        assertEquals(409, result.errorStatus().value());
        assertNull(result.recoveryCodes(), "recovery codes must not be regenerated for whoever holds the ticket");
        verify(recoveryCodes, never()).deleteByUserId(any());
        verify(tickets).invalidate(TICKET);
    }

    @Test
    void anAccountStillSettingUpCanRescanAndGetAFreshSecret() {
        mfa.setEnabled(false);

        assertEquals(200, service.startEnrollment(TICKET).getStatusCode().value());

        assertNotEquals("enrolled-secret", mfa.getSecretEncrypted());
        verify(mfaRepository).save(mfa);
    }

    @Test
    void anAccountWithNoAuthenticatorCanEnrol() {
        // Which is also where a lost phone lands: a superadmin's reset deletes the row.
        when(mfaRepository.findByUserId(userId)).thenReturn(Optional.empty());

        assertEquals(200, service.startEnrollment(TICKET).getStatusCode().value());
    }

    @Test
    void confirmingAnEnrolmentSpendsItsCodeAndItsTicket() throws Exception {
        mfa.setEnabled(false);
        String code = aValidCode();

        assertTrue(service.confirmEnrollment(TICKET, code).success());

        verify(tickets).invalidate(TICKET);
        assertTrue(mfa.getEnabled());
        assertNotNull(mfa.getLastUsedStep(), "the save that follows must not write the claim back to null");
        assertFalse(service.verifyLogin(TICKET, code).success(), "the code from the QR step cannot sign in too");
    }

    @Test
    void aWrongCodeAtEnrolmentCountsAgainstTheAccount() throws Exception {
        mfa.setEnabled(false);

        assertFalse(service.confirmEnrollment(TICKET, wrongCode()).success());

        verify(tickets).recordAccountFailure(credentialId);
    }

    private String wrongCode() throws CodeGenerationException, InterruptedException {
        return aValidCode().equals("000000") ? "000001" : "000000";
    }

    // ── Replay ───────────────────────────────────────────────────────────────────────────────────

    @Test
    void aCodeCanBeUsedOnce() throws Exception {
        String code = aValidCode();

        assertTrue(service.verifyLogin(TICKET, code).success());
        assertFalse(service.verifyLogin(TICKET, code).success());
    }

    @Test
    void anOlderCodeCannotFollowANewerOne() throws Exception {
        long now = currentStep();

        assertTrue(service.verifyLogin(TICKET, codeFor(now + 1)).success());
        assertFalse(service.verifyLogin(TICKET, codeFor(now)).success());
    }

    @Test
    void theNextCodeWorksAsUsual() throws Exception {
        long now = currentStep();

        assertTrue(service.verifyLogin(TICKET, codeFor(now - 1)).success());
        assertTrue(service.verifyLogin(TICKET, codeFor(now)).success());
    }

    @Test
    void aSpentCodeCannotRegenerateRecoveryCodes() throws Exception {
        String code = aValidCode();
        assertTrue(service.verifyLogin(TICKET, code).success());

        assertEquals(401, service.regenerateRecoveryCodes(userId, code).getStatusCode().value());
    }

    @Test
    void aFreshCodeStillRegeneratesRecoveryCodes() throws Exception {
        assertEquals(200, service.regenerateRecoveryCodes(userId, aValidCode()).getStatusCode().value());
    }

    @Test
    void aWrongCodeAtRecoveryCodeRegenerationCountsAgainstTheAccount() throws Exception {
        assertEquals(401, service.regenerateRecoveryCodes(userId, wrongCode()).getStatusCode().value());

        verify(tickets).recordAccountFailure(credentialId);
    }

    @Test
    void aLockedAccountCannotGuessItsWayToNewRecoveryCodes() throws Exception {
        when(tickets.isAccountLocked(credentialId)).thenReturn(true);

        assertEquals(429, service.regenerateRecoveryCodes(userId, aValidCode()).getStatusCode().value());

        verify(recoveryCodes, never()).deleteByUserId(any());
    }

    @Test
    void aRightCodeAtRecoveryCodeRegenerationClearsTheCount() throws Exception {
        assertEquals(200, service.regenerateRecoveryCodes(userId, aValidCode()).getStatusCode().value());

        verify(tickets).clearAccountFailures(credentialId);
    }

    // ── The count across tickets ─────────────────────────────────────────────────────────────────

    @Test
    void aWrongCodeCountsAgainstTheAccountAsWellAsTheTicket() throws Exception {
        assertFalse(service.verifyLogin(TICKET, wrongCode()).success());

        verify(tickets).recordFailedAttempt(TICKET);
        verify(tickets).recordAccountFailure(credentialId);
    }

    @Test
    void aWrongRecoveryCodeCountsToo() {
        when(recoveryCodes.findByUserIdAndCodeHashAndUsedFalse(any(), any())).thenReturn(Optional.empty());

        assertFalse(service.verifyLogin(TICKET, "ABCDE-FGHJK").success());

        verify(tickets).recordAccountFailure(credentialId);
    }

    @Test
    void aLockedAccountCannotGuessEvenWithAFreshTicketAndTheRightCode() throws Exception {
        when(tickets.isAccountLocked(credentialId)).thenReturn(true);

        var result = service.verifyLogin(TICKET, aValidCode());

        assertFalse(result.success());
        assertEquals(429, result.errorStatus().value());
        verify(mfaRepository, never()).claimTimeStep(any(), anyLong());
    }

    @Test
    void aLockedAccountCannotGuessAtEnrolmentEither() throws Exception {
        mfa.setEnabled(false);
        when(tickets.isAccountLocked(credentialId)).thenReturn(true);

        assertEquals(429, service.confirmEnrollment(TICKET, aValidCode()).errorStatus().value());
    }

    @Test
    void aSuccessfulSignInClearsTheCount() throws Exception {
        assertTrue(service.verifyLogin(TICKET, aValidCode()).success());

        verify(tickets).clearAccountFailures(credentialId);
    }
}
