package com.buyology.ecommerce.auth.service;

import com.buyology.ecommerce.auth.domain.EmailOtp;
import com.buyology.ecommerce.auth.domain.EmailOtp.OtpType;
import com.buyology.ecommerce.auth.repository.EmailOtpRepository;
import com.buyology.ecommerce.auth.service.OtpFlowFixture.Client;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;

import static com.buyology.ecommerce.auth.service.OtpFlowFixture.EMAIL;
import static com.buyology.ecommerce.auth.service.OtpFlowFixture.PASSWORD;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

/**
 * Five guesses per code only mean something if codes cannot simply be cycled.
 *
 * <p>The cooldown looked at unused rows, so burning a code's five guesses freed a new one at once, and
 * the count was read then written, so a parallel burst spent many guesses on one. Each cycle of guesses
 * could land on any account, including an admin's.
 */
class OtpGuessLimitTest {

    private final OtpFlowFixture flow;
    private final OtpFailureService failures;

    OtpGuessLimitTest() throws Exception {
        flow = new OtpFlowFixture(false);
        failures = flow.dependency(OtpFailureService.class);
        flow.anExistingAccount();
    }

    private String lastCode() {
        return flow.emailedCodes.get(flow.emailedCodes.size() - 1);
    }

    private void age(EmailOtp row, long seconds) {
        ReflectionTestUtils.setField(row, "createdAt", Instant.now().minusSeconds(seconds));
    }

    // ── The cooldown runs from the newest code, used or not ──────────────────────────────────────

    @Test
    void aBurnedResetCodeDoesNotFreeANewOneInsideTheCooldown() {
        flow.forgotPassword();
        EmailOtp burned = flow.rows.get(0);
        burned.setUsed(true);
        age(burned, 10);

        assertEquals(429, flow.forgotPassword());
        assertEquals(1, flow.emailedCodes.size());
    }

    @Test
    void aBurnedSignupCodeDoesNotFreeANewOneInsideTheCooldown() {
        flow.client().signup(PASSWORD);
        EmailOtp burned = flow.rows.get(0);
        burned.setUsed(true);
        age(burned, 10);

        assertEquals(429, flow.client().signup(PASSWORD).getStatusCode().value());
    }

    @Test
    void aNewCodeIsAvailableOnceTheCooldownHasPassed() {
        flow.forgotPassword();
        flow.rows.get(0).setUsed(true);
        age(flow.rows.get(0), 61);

        assertEquals(200, flow.forgotPassword());
    }

    @Test
    void anAnotherFlowsCodeDoesNotCountTowardsTheCooldown() {
        flow.client().signup(PASSWORD);
        age(flow.rows.get(0), 10);

        assertEquals(200, flow.forgotPassword());
    }

    // ── One guess, one claim ─────────────────────────────────────────────────────────────────────

    @Test
    void aGuessIsClaimedBeforeTheCodeIsLookedAt() {
        // What stops a parallel burst: when the claim fails the guess is not read, right or wrong.
        flow.forgotPassword();
        String code = lastCode();
        doReturn(0).when(flow.dependency(EmailOtpRepository.class)).claimAttempt(any(), anyInt());

        assertEquals(429, flow.resetPassword(code));

        assertTrue(flow.rows.get(0).getUsed());
        verify(flow.dependency(com.buyology.ecommerce.auth.repository.AuthCredentialRepository.class), never())
                .save(any());
    }

    @Test
    void aSignupGuessIsClaimedTheSameWay() {
        Client customer = flow.client();
        customer.signup(PASSWORD);
        String code = lastCode();
        doReturn(0).when(flow.dependency(EmailOtpRepository.class)).claimAttempt(any(), anyInt());

        assertEquals(429, customer.verify(code));

        assertTrue(flow.accounts.isEmpty());
    }

    @Test
    void fiveWrongGuessesEndACodeAndTheCountdownStillReads() {
        flow.forgotPassword();
        String code = lastCode();
        String wrong = OtpFlowFixture.wrongCode(code);

        for (int i = 0; i < 5; i++) {
            assertEquals(401, flow.resetPassword(wrong));
        }

        assertEquals(429, flow.resetPassword(code), "the right code is too late once the guesses are gone");
    }

    @Test
    void theRemainingCountShownToTheUserIsUnchanged() {
        var request = new com.buyology.ecommerce.auth.dto.ResetPasswordRequest();
        flow.forgotPassword();
        request.setEmail(EMAIL);
        request.setOtpCode(OtpFlowFixture.wrongCode(lastCode()));
        request.setNewPassword(PASSWORD);
        request.setRepeatPassword(PASSWORD);

        assertEquals("Invalid code. 4 attempt(s) remaining.", flow.service.resetPassword(request).getBody().getMessage());
    }

    // ── The count across codes ───────────────────────────────────────────────────────────────────

    @Test
    void aWrongResetCodeCountsAgainstTheAddress() {
        flow.forgotPassword();

        flow.resetPassword(OtpFlowFixture.wrongCode(lastCode()));

        verify(failures).recordFailure(EMAIL, OtpType.PASSWORD_RESET);
    }

    @Test
    void aWrongSignupCodeCountsAgainstTheAddress() {
        Client customer = flow.client();
        customer.signup(PASSWORD);

        customer.verify(OtpFlowFixture.wrongCode(lastCode()));

        verify(failures).recordFailure(EMAIL, OtpType.SIGNUP);
    }

    @Test
    void aBlockedAddressGetsNoNewResetCode() {
        when(failures.isBlocked(EMAIL, OtpType.PASSWORD_RESET)).thenReturn(true);

        assertEquals(429, flow.forgotPassword());

        assertTrue(flow.emailedCodes.isEmpty());
    }

    @Test
    void aBlockedAddressGetsNoNewSignupCode() {
        when(failures.isBlocked(EMAIL, OtpType.SIGNUP)).thenReturn(true);

        assertEquals(429, flow.client().signup(PASSWORD).getStatusCode().value());

        assertTrue(flow.emailedCodes.isEmpty());
    }

    @Test
    void aBlockedAddressCannotGuessEvenWithTheRightCode() {
        flow.forgotPassword();
        String code = lastCode();
        when(failures.isBlocked(EMAIL, OtpType.PASSWORD_RESET)).thenReturn(true);

        assertEquals(429, flow.resetPassword(code));

        verify(flow.dependency(EmailOtpRepository.class), never()).claimAttempt(any(), anyInt());
    }

    @Test
    void aBlockedSignupCannotBeVerifiedEither() {
        Client customer = flow.client();
        customer.signup(PASSWORD);
        String code = lastCode();
        when(failures.isBlocked(EMAIL, OtpType.SIGNUP)).thenReturn(true);

        assertEquals(429, customer.verify(code));

        assertTrue(flow.accounts.isEmpty());
    }

    @Test
    void anUnregisteredAddressIsNotRevealedByTheBlock() {
        // forgotPassword answers an unknown address before the block is consulted.
        when(flow.dependency(com.buyology.ecommerce.auth.repository.AuthCredentialRepository.class)
                .findByEmailAndProvider(EMAIL, "LOCAL")).thenReturn(java.util.Optional.empty());
        when(failures.isBlocked(EMAIL, OtpType.PASSWORD_RESET)).thenReturn(true);

        assertEquals(200, flow.forgotPassword());
    }

    @Test
    void aCorrectResetClearsTheCount() {
        flow.forgotPassword();

        assertEquals(200, flow.resetPassword(lastCode()));

        verify(failures).clear(EMAIL, OtpType.PASSWORD_RESET);
    }

    @Test
    void aSignupGuessBlockDoesNotStopAPasswordReset() {
        when(failures.isBlocked(EMAIL, OtpType.SIGNUP)).thenReturn(true);

        assertEquals(200, flow.forgotPassword());
    }
}
