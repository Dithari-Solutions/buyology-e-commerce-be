package com.buyology.ecommerce.auth.service;

import com.buyology.ecommerce.auth.domain.EmailOtp;
import com.buyology.ecommerce.auth.domain.EmailOtp.OtpType;
import com.buyology.ecommerce.auth.dto.OtpVerifyRequest;
import com.buyology.ecommerce.auth.repository.EmailOtpRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * A superadmin creating an admin gets no session for that admin. It used to sign the new account in,
 * which put its refresh cookie in the superadmin's browser (the next refresh changed who they were) and,
 * with two-factor sign-in on, handed the superadmin the new admin's enrolment ticket.
 */
class AdminCreationSessionTest {

    private static final String NEW_ADMIN = "new.admin@dithari.com";

    @Test
    void creatingAnAdminIssuesNoSessionForIt() throws Exception {
        OtpFlowFixture fixture = new OtpFlowFixture(false);
        EmailOtp pending = new EmailOtp();
        pending.setEmail(NEW_ADMIN);
        pending.setType(OtpType.SIGNUP);
        pending.setOtpCode("123456");
        pending.setPasswordHash("hash");
        pending.setFirstName("New");
        pending.setLastName("Admin");
        pending.setExpiresAt(Instant.now().plusSeconds(300));
        fixture.dependency(EmailOtpRepository.class).save(pending);

        OtpVerifyRequest request = new OtpVerifyRequest();
        request.setEmail(NEW_ADMIN);
        request.setOtpCode("123456");
        MockHttpServletRequest http = new MockHttpServletRequest("POST", "/auth/admin/verify-otp");
        http.addHeader("X-Client-Type", "dashboard");

        var response = fixture.service.adminVerifyOtp(request, http);

        assertEquals(200, response.getStatusCode().value());
        assertNull(response.getBody().getData(), "no token for the new account");
        assertNull(response.getHeaders().getFirst(HttpHeaders.SET_COOKIE), "and no cookie in the creator's browser");
        verify(fixture.service, never()).buildSigninResponse(any(), any());
        verify(fixture.service, never()).buildSigninResponse(any(), any(), org.mockito.ArgumentMatchers.anyBoolean());
        assertEquals(1, fixture.accounts.size(), "the account itself is still created");
        assertEquals(NEW_ADMIN, fixture.accounts.get(0).getEmail());
    }
}
