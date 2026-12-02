package com.buyology.ecommerce.auth.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.dto.SignInResponse;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.common.audit.AuditActions;
import com.buyology.ecommerce.common.audit.AuditService;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import java.lang.reflect.Constructor;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * With two-factor sign-in on, the n8n service account still gets a session, but only through the exempt
 * list AND the exempt key, and every such sign-in is audited. Everyone else still gets the challenge.
 */
class MfaExemptSignInTest {

    private static final String N8N = "n8n@dithari.com";
    private static final String KEY = "exempt-key-0123456789-abcdefghijklmnopqrstuvwxyz";

    private final TokenService tokens = mock(TokenService.class);
    private final MfaService mfa = mock(MfaService.class);
    private final AuditService audit = mock(AuditService.class);
    private final UserRepository users = mock(UserRepository.class);
    private final UserRoleRepository roles = mock(UserRoleRepository.class);
    private final AuthCredentials login = new AuthCredentials();
    private final UUID userId = UUID.randomUUID();

    private AuthService service(boolean mfaEnabled, String exemptEmails) throws Exception {
        MfaExemptions exemptions = new MfaExemptions(mfaEnabled, exemptEmails, KEY,
                mock(AuthCredentialRepository.class), roles);
        Constructor<?> ctor = AuthService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        Object[] arguments = new Object[types.length];
        int booleans = 0;
        for (int i = 0; i < types.length; i++) {
            arguments[i] = types[i] == UserRepository.class ? users
                    : types[i] == UserRoleRepository.class ? roles
                    : types[i] == MfaService.class ? mfa
                    : types[i] == TokenService.class ? tokens
                    : types[i] == AuditService.class ? audit
                    : types[i] == MfaExemptions.class ? exemptions
                    // mfaEnabled comes first, then the require-nonce switch.
                    : types[i] == boolean.class ? (Object) (booleans++ == 0 && mfaEnabled)
                    : mock(types[i]);
        }
        return (AuthService) ctor.newInstance(arguments);
    }

    private ResponseEntity<ApiResponse<SignInResponse>> signIn(AuthService service, String key, String... roleNames) {
        login.setId(UUID.randomUUID());
        login.setUserId(userId);
        login.setEmail(N8N);
        login.setProvider("LOCAL");
        Users user = new Users();
        user.setId(userId);
        user.setUserType(Users.UserType.ADMIN);
        when(users.findById(userId)).thenReturn(Optional.of(user));
        when(roles.findRoleNamesByUserId(userId)).thenReturn(List.of(roleNames));
        when(mfa.buildChallenge(login)).thenReturn(SignInResponse.mfaChallenge(false, "ticket"));
        when(tokens.isDashboardOrigin(any())).thenReturn(true);
        when(tokens.generateAccessToken(any(), anyString(), any())).thenReturn("access-token");
        when(tokens.generateRefreshToken(any(), any(), any())).thenReturn(new TokenService.IssuedRefreshToken(null, "raw"));
        when(tokens.buildRefreshTokenCookieString(anyString(), anyString())).thenReturn("dashboard_refresh_token=raw");

        // What the n8n HTTP node sends: no Origin, the dashboard audience and, here, the exempt key.
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/auth/admin/signin");
        request.addHeader("X-Client-Type", "dashboard");
        if (key != null) {
            request.addHeader(MfaExemptions.HEADER, key);
        }
        return service.buildSigninResponse(login, request);
    }

    @Test
    void theServiceAccountWithItsKeyGetsASessionAndTheSignInIsAudited() throws Exception {
        var response = signIn(service(true, N8N), KEY, "ADMIN");

        assertEquals(200, response.getStatusCode().value());
        assertEquals("access-token", response.getBody().getData().getAccessToken());
        assertNull(response.getBody().getData().getMfaToken());
        verify(mfa, never()).buildChallenge(any());
        verify(audit).logSuccess(AuditActions.MFA_EXEMPT_SIGNIN, AuditActions.USERS, userId.toString());
    }

    @Test
    void withoutTheKeyTheServiceAccountIsChallengedLikeEveryoneElse() throws Exception {
        var response = signIn(service(true, N8N), null, "ADMIN");

        assertEquals("ticket", response.getBody().getData().getMfaToken());
        assertNull(response.getBody().getData().getAccessToken());
        verify(audit, never()).logSuccess(eq(AuditActions.MFA_EXEMPT_SIGNIN), any(), any());
    }

    @Test
    void aSuperadminOnTheListIsStillChallenged() throws Exception {
        var response = signIn(service(true, N8N), KEY, "ADMIN", "SUPERADMIN");

        assertEquals("ticket", response.getBody().getData().getMfaToken());
        assertNull(response.getBody().getData().getAccessToken());
    }

    @Test
    void anUnlistedAdminWithTheKeyIsStillChallenged() throws Exception {
        var response = signIn(service(true, "someone.else@dithari.com"), KEY, "ADMIN");

        assertEquals("ticket", response.getBody().getData().getMfaToken());
    }

    @Test
    void withTwoFactorOffNothingIsAuditedAsAnExemption() throws Exception {
        var response = signIn(service(false, N8N), KEY, "ADMIN");

        assertEquals("access-token", response.getBody().getData().getAccessToken());
        verify(audit, never()).logSuccess(eq(AuditActions.MFA_EXEMPT_SIGNIN), any(), any());
    }
}
