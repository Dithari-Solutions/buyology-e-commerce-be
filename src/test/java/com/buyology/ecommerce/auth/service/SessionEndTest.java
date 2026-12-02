package com.buyology.ecommerce.auth.service;

import com.buyology.ecommerce.admin.dto.ChangeAdminPasswordRequest;
import com.buyology.ecommerce.admin.service.AdminUserService;
import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.EmailOtp;
import com.buyology.ecommerce.auth.domain.RefreshToken.RevokeReason;
import com.buyology.ecommerce.auth.dto.ResetPasswordRequest;
import com.buyology.ecommerce.auth.dto.SignInResponse;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.repository.EmailOtpRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.infrastructure.filter.JwtAuthenticationFilter;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.lang.reflect.Constructor;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** A password reset ends every session the account has, and the access tokens they already hold. */
class SessionEndTest {

    private static final String EMAIL = "customer@example.com";
    private static final String CODE = "123456";

    private final TokenService tokens = mock(TokenService.class);
    private final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final UUID userId = UUID.randomUUID();
    private final AuthCredentials login = new AuthCredentials();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private boolean authenticates(int versionInToken) throws Exception {
        login.setId(UUID.randomUUID());
        login.setUserId(userId);
        login.setIsActive(true);
        Users user = new Users();
        user.setId(userId);
        user.setUserType(Users.UserType.CUSTOMER);
        user.setStatus("ACTIVE");
        when(tokens.validateAccessToken("token")).thenReturn(true);
        when(tokens.getAuthCredentialId("token")).thenReturn(login.getId());
        when(tokens.getAudience("token")).thenReturn("web");
        when(tokens.getTokenVersion("token")).thenReturn(versionInToken);
        when(credentials.findById(login.getId())).thenReturn(Optional.of(login));
        when(users.findById(userId)).thenReturn(Optional.of(user));

        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(tokens, credentials, users,
                mock(UserRoleRepository.class), mock(RolePermissionRepository.class),
                mock(UserPermissionRepository.class));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/orders");
        request.addHeader("Authorization", "Bearer token");
        SecurityContextHolder.clearContext();
        filter.doFilter(request, new MockHttpServletResponse(), mock(FilterChain.class));
        return SecurityContextHolder.getContext().getAuthentication() != null;
    }

    @Test
    void anAccessTokenFromBeforeAResetStopsWorking() throws Exception {
        login.setTokenVersion(1);

        assertFalse(authenticates(0));
    }

    @Test
    void anAccessTokenOfTheCurrentVersionWorks() throws Exception {
        login.setTokenVersion(1);

        assertTrue(authenticates(1));
    }

    @Test
    void aLoginThatWasNeverResetAcceptsTokensFromBeforeTheRollout() throws Exception {
        assertTrue(authenticates(0));
    }

    private AuthService authServiceOn(Object... stubs) throws Exception {
        Constructor<?> ctor = AuthService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        Object[] arguments = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            Object chosen = null;
            for (Object stub : stubs) {
                if (types[i].isInstance(stub)) chosen = stub;
            }
            arguments[i] = chosen != null ? chosen : types[i].isPrimitive() ? (Object) false : mock(types[i]);
        }
        return (AuthService) ctor.newInstance(arguments);
    }

    @Test
    void aPasswordResetEndsEverySessionAndEveryAccessToken() throws Exception {
        EmailOtpRepository otps = mock(EmailOtpRepository.class);
        RefreshTokenRepository refreshTokens = mock(RefreshTokenRepository.class);
        EmailOtp otp = new EmailOtp();
        otp.setEmail(EMAIL);
        otp.setType(EmailOtp.OtpType.PASSWORD_RESET);
        otp.setOtpCode(CODE);
        otp.setExpiresAt(Instant.now().plusSeconds(300));
        when(otps.findTopByEmailAndUsedFalseAndTypeOrderByCreatedAtDesc(EMAIL, EmailOtp.OtpType.PASSWORD_RESET))
                .thenReturn(Optional.of(otp));
        when(otps.claimAttempt(any(), anyInt())).thenReturn(1);
        when(credentials.findByEmailAndProvider(EMAIL, "LOCAL")).thenReturn(Optional.of(login));
        login.setTokenVersion(2);

        ResetPasswordRequest request = new ResetPasswordRequest();
        request.setEmail(EMAIL);
        request.setOtpCode(CODE);
        request.setNewPassword("Buyology2026!");
        request.setRepeatPassword("Buyology2026!");

        assertEquals(200, authServiceOn(otps, refreshTokens, credentials).resetPassword(request)
                .getStatusCode().value());

        assertEquals(3, login.getTokenVersion());
        verify(refreshTokens).revokeSessions(eq(login), eq(RevokeReason.PASSWORD_RESET), any(Instant.class));
    }

    private ResponseEntity<ApiResponse<SignInResponse>> signIn(Users.UserType type, String clientType, String role)
            throws Exception {
        return signIn(type, clientType, role, null);
    }

    private ResponseEntity<ApiResponse<SignInResponse>> signIn(Users.UserType type, String clientType, String role,
                                                               String origin) throws Exception {
        UserRepository accounts = mock(UserRepository.class);
        UserRoleRepository roles = mock(UserRoleRepository.class);
        MfaService mfa = mock(MfaService.class);
        login.setId(UUID.randomUUID());
        login.setUserId(userId);
        Users user = new Users();
        user.setId(userId);
        user.setUserType(type);
        when(accounts.findById(userId)).thenReturn(Optional.of(user));
        when(roles.findRoleNamesByUserId(userId)).thenReturn(role == null ? List.of() : List.of(role));
        when(mfa.buildChallenge(login)).thenReturn(SignInResponse.mfaChallenge(false, "ticket"));

        Constructor<?> ctor = AuthService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        Object[] arguments = new Object[types.length];
        int booleans = 0;
        for (int i = 0; i < types.length; i++) {
            arguments[i] = types[i] == UserRepository.class ? accounts
                    : types[i] == UserRoleRepository.class ? roles
                    : types[i] == MfaService.class ? mfa
                    : types[i] == TokenService.class ? tokens
                    : types[i] == boolean.class ? (Object) (booleans++ == 0)
                    : mock(types[i]);
        }
        when(tokens.generateRefreshToken(any(), any(), any()))
                .thenReturn(new TokenService.IssuedRefreshToken(null, "raw"));
        // What TokenService.isDashboardOrigin answers with no list configured, for the two cases used here.
        when(tokens.isDashboardOrigin(any())).thenAnswer(call -> call.getArgument(0) == null
                || "https://dashboard.buyology.online".equals(call.getArgument(0)));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Client-Type", clientType);
        if (origin != null) {
            request.addHeader("Origin", origin);
        }
        return ((AuthService) ctor.newInstance(arguments)).buildSigninResponse(login, request);
    }

    @Test
    void aDashboardSignInIsOnlyStartedFromADashboardHost() throws Exception {
        // Any site on the CORS list can send X-Client-Type: dashboard with credentials (DSH-02).
        assertEquals(403, signIn(Users.UserType.ADMIN, "dashboard", "SUPERADMIN", "https://buyology.online")
                .getStatusCode().value());
        assertEquals(200, signIn(Users.UserType.ADMIN, "dashboard", "SUPERADMIN", "https://dashboard.buyology.online")
                .getStatusCode().value());
    }

    @Test
    void signInAndTheFilterAgreeOnWhoIsPrivileged() throws Exception {
        // The filter refused these roles outside the dashboard while sign-in let them through with no
        // second factor. The account stays a customer type, so only the role can give it away.
        // COURIER_ADMIN reads every order, and MARKETING, STORE_ADMIN and custom roles were not on the old
        // list at all: any role makes an account privileged now.
        for (String role : List.of("PROCUREMENT", "REPAIR", "SUPPLIER", "CUSTOMER_SUPPORT",
                "COURIER_ADMIN", "MARKETING", "STORE_ADMIN", "WAREHOUSE_TEAM")) {
            assertEquals(403, signIn(Users.UserType.CUSTOMER, "web", role).getStatusCode().value(), role);

            var challenge = signIn(Users.UserType.CUSTOMER, "dashboard", role);
            assertEquals(200, challenge.getStatusCode().value(), role);
            assertEquals("ticket", challenge.getBody().getData().getMfaToken(), role);
        }
    }

    @Test
    void customersAreNotAskedForASecondFactor() throws Exception {
        // A customer holds no role at all.
        var response = signIn(Users.UserType.CUSTOMER, "web", null);

        assertEquals(200, response.getStatusCode().value());
        assertNull(response.getBody().getData().getMfaToken());
    }

    @Test
    void endingSessionsAlsoClosesTheGraceOnTokensRotatedAMomentAgo() {
        // The thief's token was rotated seconds before the reset. Revoking only the live rows would
        // leave it inside the grace, able to mint a new pair after the reset.
        RefreshTokenRepository repository = mock(RefreshTokenRepository.class, CALLS_REAL_METHODS);
        doReturn(1).when(repository).closeRotationGrace(any(), any(), any());
        doReturn(2).when(repository).revokeAllActiveByAuthCredential(any(), any(), any());
        Instant now = Instant.now();

        assertEquals(2, repository.revokeSessions(login, RevokeReason.PASSWORD_RESET, now),
                "the count is of live sessions: the dashboard shows it to the admin");

        verify(repository).closeRotationGrace(login, RevokeReason.PASSWORD_RESET, now);
        verify(repository).revokeAllActiveByAuthCredential(login, RevokeReason.PASSWORD_RESET, now);
    }

    @Test
    void anAdminPasswordChangeEndsSessionsAndAccessTokensToo() throws Exception {
        // The lost-access recovery path: whoever held the account must not keep an open token.
        Constructor<?> ctor = AdminUserService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        RefreshTokenRepository refreshTokens = mock(RefreshTokenRepository.class);
        Object[] arguments = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            arguments[i] = types[i] == AuthCredentialRepository.class ? credentials
                    : types[i] == UserRepository.class ? users
                    : types[i] == RefreshTokenRepository.class ? refreshTokens
                    : mock(types[i]);
        }
        AdminUserService service = (AdminUserService) ctor.newInstance(arguments);
        Users admin = new Users();
        admin.setId(userId);
        admin.setUserType(Users.UserType.ADMIN);
        when(users.findById(userId)).thenReturn(Optional.of(admin));
        login.setProvider("LOCAL");
        when(credentials.findByUserId(userId)).thenReturn(List.of(login));
        ChangeAdminPasswordRequest request = new ChangeAdminPasswordRequest();
        request.setNewPassword("Buyology2026!");

        assertEquals(200, service.changeAdminPassword(userId, request).getStatusCode().value());

        assertEquals(1, login.getTokenVersion());
        verify(refreshTokens).revokeSessions(eq(login), eq(RevokeReason.ADMIN_ACTION), any(Instant.class));
    }
}
