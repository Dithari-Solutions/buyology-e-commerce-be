package com.buyology.ecommerce.auth.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.RefreshToken;
import com.buyology.ecommerce.auth.dto.SignInResponse;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.common.audit.AuditService;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Constructor;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Distributor sessions: their own audience, their own refresh cookie, their own origins. A distributor
 * member can never get a staff session, a staff account never a distributor one, and the distributor
 * site can never refresh either kind from the other's origin.
 */
class DistributorSessionTest {

    private static final String SECRET = "unit-test-signing-secret-which-is-long-enough-1234567890";
    private static final String DISTRIBUTOR_ORIGIN = "https://distributor.dithari.com";
    private static final String DASHBOARD_ORIGIN = "https://dashboard.dithari.com";

    private final RefreshTokenRepository refreshRepo = mock(RefreshTokenRepository.class);
    private final TokenService tokens = new TokenService(refreshRepo, mock(UserRoleRepository.class),
            mock(RolePermissionRepository.class), mock(UserPermissionRepository.class), SECRET, "buyology-ecommerce-service",
            15, 7, true, 30);

    // ── TokenService ─────────────────────────────────────────────────────────────

    @Test
    void theDistributorOriginIsItsOwnList() {
        assertThat(tokens.isDistributorOrigin(DISTRIBUTOR_ORIGIN)).isTrue();
        assertThat(tokens.isDistributorOrigin(DISTRIBUTOR_ORIGIN + "/")).isTrue();
        assertThat(tokens.isDistributorOrigin(DASHBOARD_ORIGIN)).isFalse();
        assertThat(tokens.isDistributorOrigin("null")).isFalse();
        // And the staff dashboard list does not contain it.
        assertThat(tokens.isDashboardOrigin(DISTRIBUTOR_ORIGIN)).isFalse();
        assertThat(tokens.isDashboardOrigin(DASHBOARD_ORIGIN)).isTrue();
    }

    @Test
    void theDistributorOriginsCanBeConfigured() {
        ReflectionTestUtils.setField(tokens, "distributorAllowedOrigins", "https://staging-distributor.dithari.com, http://localhost:3006");
        assertThat(tokens.isDistributorOrigin("http://localhost:3006")).isTrue();
        assertThat(tokens.isDistributorOrigin(DISTRIBUTOR_ORIGIN)).as("a set list is the whole answer").isFalse();
        ReflectionTestUtils.setField(tokens, "distributorAllowedOrigins", "");
        ReflectionTestUtils.setField(tokens, "distributorBaseUrl", "https://partners.dithari.com/app");
        assertThat(tokens.distributorOrigins()).containsExactly(DISTRIBUTOR_ORIGIN, "https://partners.dithari.com");
    }

    @Test
    void theDistributorHasItsOwnCookieSlot() {
        assertThat(TokenService.refreshCookieNameFor("distributor")).isEqualTo("refresh_token_distributor");
        assertThat(TokenService.refreshCookieNameFor("dashboard")).isEqualTo("refresh_token_dashboard");
        assertThat(TokenService.refreshCookieNameFor("web")).isEqualTo("refresh_token");
        assertThat(tokens.buildRefreshTokenCookieString("abc", "distributor"))
                .startsWith("refresh_token_distributor=abc").contains("Path=/auth/refresh").contains("HttpOnly");
    }

    @Test
    void aDistributorSessionIsCappedLikeAStaffOne() {
        Instant start = Instant.parse("2026-11-29T00:00:00Z");
        assertThat(tokens.sessionEndsAt(start, "distributor")).isEqualTo(start.plus(12, ChronoUnit.HOURS));
    }

    @Test
    void aDistributorSessionCannotBeRefreshedFromTheStaffDashboard() {
        AuthCredentials login = new AuthCredentials();
        login.setId(UUID.randomUUID());
        login.setUserId(UUID.randomUUID());
        RefreshToken stored = new RefreshToken(login, "hash", Instant.now().plus(1, ChronoUnit.DAYS), "ua");
        stored.setClientType("distributor");
        stored.setFamilyId(UUID.randomUUID());
        stored.setSessionStartedAt(Instant.now());
        when(refreshRepo.findByToken(anyString())).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> tokens.rotateTokens("raw", "ua", "dashboard", DASHBOARD_ORIGIN))
                .isInstanceOf(TokenService.DashboardOriginRefusedException.class);
        // Nothing was claimed or revoked by the refused attempt.
        verify(refreshRepo, never()).claimForRotation(any(), any(), any(), any());
    }

    // ── AuthService.buildSigninResponse ──────────────────────────────────────────

    private final TokenService mockTokens = mock(TokenService.class);
    private final UserRepository users = mock(UserRepository.class);
    private final UserRoleRepository roles = mock(UserRoleRepository.class);
    private final AuthCredentials login = new AuthCredentials();
    private final UUID userId = UUID.randomUUID();

    private AuthService authService() throws Exception {
        login.setId(UUID.randomUUID());
        login.setUserId(userId);
        Users user = new Users();
        user.setId(userId);
        user.setUserType(Users.UserType.ADMIN);
        user.setStatus("ACTIVE");
        when(users.findById(userId)).thenReturn(Optional.of(user));
        when(mockTokens.isDistributorOrigin(DISTRIBUTOR_ORIGIN)).thenReturn(true);
        when(mockTokens.isDashboardOrigin(DASHBOARD_ORIGIN)).thenReturn(true);
        when(mockTokens.generateAccessToken(any(), anyString(), any())).thenReturn("access");
        when(mockTokens.generateRefreshToken(any(), any(), anyString()))
                .thenReturn(new TokenService.IssuedRefreshToken(null, "refresh"));
        when(mockTokens.buildRefreshTokenCookieString(anyString(), anyString())).thenAnswer(call -> "cookie-" + call.getArgument(1));

        Constructor<?> ctor = AuthService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        Object[] arguments = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            arguments[i] = types[i] == UserRepository.class ? users
                    : types[i] == UserRoleRepository.class ? roles
                    : types[i] == TokenService.class ? mockTokens
                    : types[i] == AuditService.class ? mock(AuditService.class)
                    : types[i] == AuthCredentialRepository.class ? mock(AuthCredentialRepository.class)
                    // mfa.enabled off: this is about audiences, not the second factor.
                    : types[i] == boolean.class ? (Object) false
                    : mock(types[i]);
        }
        return (AuthService) ctor.newInstance(arguments);
    }

    private static MockHttpServletRequest request(String clientType, String origin) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/auth/mfa/verify");
        request.addHeader("X-Client-Type", clientType);
        request.addHeader("Origin", origin);
        return request;
    }

    @Test
    void aDistributorMemberSignsInOnlyAsADistributorFromTheDistributorSite() throws Exception {
        AuthService service = authService();
        when(roles.findRoleNamesByUserId(userId)).thenReturn(List.of("DISTRIBUTOR"));

        ResponseEntity<ApiResponse<SignInResponse>> ok = service.buildSigninResponse(login, request("distributor", DISTRIBUTOR_ORIGIN));
        assertThat(ok.getStatusCode().value()).isEqualTo(200);
        assertThat(ok.getHeaders().getFirst("Set-Cookie")).isEqualTo("cookie-distributor");
        verify(mockTokens).generateAccessToken(eq(login), eq("distributor"), any());

        assertThat(service.buildSigninResponse(login, request("dashboard", DASHBOARD_ORIGIN)).getStatusCode().value())
                .as("never a staff session").isEqualTo(403);
        assertThat(service.buildSigninResponse(login, request("distributor", DASHBOARD_ORIGIN)).getStatusCode().value())
                .as("never from another origin").isEqualTo(403);
        assertThat(service.buildSigninResponse(login, request("web", "https://dithari.com")).getStatusCode().value())
                .isEqualTo(403);
    }

    @Test
    void staffAndCustomersCannotSignInToTheDistributorDashboard() throws Exception {
        AuthService service = authService();
        when(roles.findRoleNamesByUserId(userId)).thenReturn(List.of("SUPERADMIN"));
        assertThat(service.buildSigninResponse(login, request("distributor", DISTRIBUTOR_ORIGIN)).getStatusCode().value())
                .isEqualTo(403);
        // The staff dashboard is unchanged for staff.
        assertThat(service.buildSigninResponse(login, request("dashboard", DASHBOARD_ORIGIN)).getStatusCode().value())
                .isEqualTo(200);

        when(roles.findRoleNamesByUserId(userId)).thenReturn(List.of());
        users.findById(userId).ifPresent(u -> u.setUserType(Users.UserType.CUSTOMER));
        assertThat(service.buildSigninResponse(login, request("distributor", DISTRIBUTOR_ORIGIN)).getStatusCode().value())
                .isEqualTo(403);
    }
}
