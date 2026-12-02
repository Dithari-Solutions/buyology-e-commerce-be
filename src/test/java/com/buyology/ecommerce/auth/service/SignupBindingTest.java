package com.buyology.ecommerce.auth.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.EmailOtp;
import com.buyology.ecommerce.auth.domain.EmailOtp.OtpType;
import com.buyology.ecommerce.auth.repository.EmailOtpRepository;
import com.buyology.ecommerce.auth.service.OtpFlowFixture.Client;
import com.buyology.ecommerce.common.utils.PasswordUtils;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static com.buyology.ecommerce.auth.service.OtpFlowFixture.ATTACKER_PASSWORD;
import static com.buyology.ecommerce.auth.service.OtpFlowFixture.EMAIL;
import static com.buyology.ecommerce.auth.service.OtpFlowFixture.PASSWORD;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * A signup code finishes the signup that client started, and no other.
 *
 * <p>Each {@code /auth/signup} used to replace the pending row, password hash included, and verify-otp
 * built the account from the newest row. So an attacker who signed up a target's address during their
 * signup could have the target type in the newest code and create the account with the attacker's
 * password. The binding is an HttpOnly cookie rather than a response field, so that clients need no
 * release: a cookie jar echoes it by itself, including on installed mobile builds.
 */
class SignupBindingTest {

    private final OtpFlowFixture flow;

    SignupBindingTest() throws Exception {
        flow = new OtpFlowFixture(false);
    }

    private AuthCredentials theAccount() {
        assertEquals(1, flow.accounts.size());
        return flow.accounts.get(0);
    }

    private String lastCode() {
        return flow.emailedCodes.get(flow.emailedCodes.size() - 1);
    }

    @Test
    void theClientThatStartedTheSignupFinishesIt() {
        Client customer = flow.client();

        assertEquals(200, customer.signup(PASSWORD).getStatusCode().value());
        assertNotNull(customer.nonce);
        assertEquals(200, customer.verify(lastCode()));

        assertTrue(PasswordUtils.verifyPassword(PASSWORD, theAccount().getPasswordHash()));
    }

    @Test
    void theResponseBodyIsUnchanged() {
        var body = flow.client().signup(PASSWORD).getBody();

        assertEquals("OTP sent to " + EMAIL, body.getData());
        assertEquals("Verification code sent. Please check your inbox.", body.getMessage());
    }

    @Test
    void aSecondSignupDoesNotReplaceThePendingOne() {
        Client customer = flow.client();
        customer.signup(PASSWORD);
        EmailOtp pending = flow.rows.get(0);

        flow.client().signup(ATTACKER_PASSWORD);

        assertFalse(pending.getUsed(), "another client's signup must not cancel this one");
        assertTrue(PasswordUtils.verifyPassword(PASSWORD, pending.getPasswordHash()));
        assertEquals(2, flow.rows.size());
    }

    @Test
    void theNewestCodeCannotCreateTheAttackersAccountThroughTheTargetsBrowser() {
        // The attack: the target is signing up, the attacker signs the same address up, and the target
        // types in the newest code from their inbox. That code belongs to the attacker's row.
        Client target = flow.client();
        target.signup(PASSWORD);
        String targetsCode = lastCode();
        flow.client().signup(ATTACKER_PASSWORD);
        String attackersCode = lastCode();
        assertNotEquals(targetsCode, attackersCode);

        assertEquals(401, target.verify(attackersCode));
        assertTrue(flow.accounts.isEmpty(), "no account may come out of the attacker's row");

        assertEquals(200, target.verify(targetsCode));
        assertTrue(PasswordUtils.verifyPassword(PASSWORD, theAccount().getPasswordHash()));
    }

    @Test
    void theAttackerCannotFinishWithTheTargetsCode() {
        Client target = flow.client();
        target.signup(PASSWORD);
        String targetsCode = lastCode();
        Client attacker = flow.client();
        attacker.signup(ATTACKER_PASSWORD);

        assertEquals(401, attacker.verify(targetsCode));

        assertTrue(flow.accounts.isEmpty());
    }

    @Test
    void aGuessAgainstAnotherClientsRowCannotBurnIt() {
        Client target = flow.client();
        target.signup(PASSWORD);
        String targetsCode = lastCode();
        Client attacker = flow.client();
        attacker.signup(ATTACKER_PASSWORD);

        for (int i = 0; i < 5; i++) {
            attacker.verify(OtpFlowFixture.wrongCode(targetsCode));
        }

        assertEquals(200, target.verify(targetsCode));
    }

    @Test
    void someoneRestartingOnASecondDeviceGetsAFreshCodeThatWorksThere() {
        flow.client().signup(PASSWORD);
        Client secondDevice = flow.client();
        secondDevice.signup(PASSWORD);

        assertEquals(200, secondDevice.verify(lastCode()));
    }

    @Test
    void resendingFromTheSameClientMakesTheNewCodeTheOneThatWorks() {
        // The app has no resend endpoint: it submits /auth/signup again.
        Client customer = flow.client();
        customer.signup(PASSWORD);
        String firstCode = lastCode();
        customer.signup(PASSWORD);

        assertEquals(401, customer.verify(firstCode));
        assertEquals(200, customer.verify(lastCode()));
    }

    @Test
    void aClientThatKeepsNoCookiesCanStillFinishDuringTheTransition() {
        // Installed builds with a cookie jar that does not hold this cookie must not be stranded.
        Client oldBuild = flow.client();
        oldBuild.signup(PASSWORD);
        oldBuild.nonce = null;

        assertEquals(200, oldBuild.verify(lastCode()));
    }

    @Test
    void onceRequiredAClientWithNoCookieIsRefused() throws Exception {
        OtpFlowFixture strict = new OtpFlowFixture(true);
        Client oldBuild = strict.client();
        oldBuild.signup(PASSWORD);
        String code = strict.emailedCodes.get(0);
        oldBuild.nonce = null;

        assertEquals(400, oldBuild.verify(code));
        assertTrue(strict.accounts.isEmpty());
    }

    @Test
    void onceRequiredTheRightClientStillFinishes() throws Exception {
        OtpFlowFixture strict = new OtpFlowFixture(true);
        Client customer = strict.client();
        customer.signup(PASSWORD);

        assertEquals(200, customer.verify(strict.emailedCodes.get(0)));
    }

    @Test
    void aCookieNeverFallsBackToARowBoundToSomeoneElse() {
        Client someoneElse = flow.client();
        someoneElse.signup(PASSWORD);
        Client stale = flow.client();
        stale.nonce = "a-cookie-from-some-other-attempt";

        assertEquals(400, stale.verify(lastCode()));
        assertTrue(flow.accounts.isEmpty());
    }

    @Test
    void aRowFromBeforeBindingStillVerifies() {
        // Written by the old replica during a rolling deploy, or just before it.
        Client customer = flow.client();
        customer.signup(PASSWORD);
        flow.rows.get(0).setClientNonceHash(null);

        assertEquals(200, customer.verify(lastCode()));
    }

    @Test
    void finishingRetiresEveryOtherPendingSignupForThatAddress() {
        Client customer = flow.client();
        customer.signup(PASSWORD);
        String firstCode = lastCode();
        Client secondDevice = flow.client();
        secondDevice.signup(PASSWORD);
        assertEquals(200, secondDevice.verify(lastCode()));

        verify(flow.dependency(EmailOtpRepository.class)).invalidateAllForEmailAndType(EMAIL, OtpType.SIGNUP);
        assertTrue(flow.rows.stream().allMatch(EmailOtp::getUsed));
        assertNotEquals(200, customer.verify(firstCode));
        assertEquals(1, flow.accounts.size(), "a second LOCAL row locks both accounts out of sign-in");
    }

    @Test
    void aSecondPendingRowCannotCreateASecondLoginEvenIfItWasNotRetired() {
        Client customer = flow.client();
        customer.signup(PASSWORD);
        String firstCode = lastCode();
        Client secondDevice = flow.client();
        secondDevice.signup(PASSWORD);
        assertEquals(200, secondDevice.verify(lastCode()));
        flow.rows.get(0).setUsed(false); // a row that slipped past the invalidation

        assertEquals(409, customer.verify(firstCode));
        assertEquals(1, flow.accounts.size());
    }

    @Test
    void onlyAHashOfTheNonceIsStored() {
        Client customer = flow.client();
        customer.signup(PASSWORD);

        assertEquals(SecurityUtils.sha256Hex(customer.nonce), flow.rows.get(0).getClientNonceHash());
    }

    @Test
    void eachSignupGetsItsOwnNonce() {
        Client first = flow.client();
        first.signup(PASSWORD);
        Client second = flow.client();
        second.signup(PASSWORD);

        assertNotEquals(first.nonce, second.nonce);
    }

    @Test
    void theCookieIsHttpOnlyAndOnlyGoesToTheVerifyStep() {
        TokenService tokens = new TokenService(null, mock(UserRoleRepository.class),
                mock(RolePermissionRepository.class), mock(UserPermissionRepository.class),
                "unit-test-signing-secret-which-is-long-enough-1234567890", "issuer", 15, 7, true, 30);

        List<String> parts = List.of(tokens.buildSignupNonceCookieString("value", Duration.ofMinutes(10)).split("; "));

        assertEquals("signup_nonce=value", parts.get(0));
        assertTrue(parts.containsAll(List.of("Path=/auth/verify-otp", "Max-Age=600", "HttpOnly", "Secure", "SameSite=None")),
                parts.toString());
    }
}
