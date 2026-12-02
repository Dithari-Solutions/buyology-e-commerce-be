package com.buyology.ecommerce.auth.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.RefreshToken;
import com.buyology.ecommerce.auth.domain.RefreshToken.RevokeReason;
import com.buyology.ecommerce.auth.dto.SignInResponse;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * An access token names the sign-in session it belongs to, and a refresh cookie says whose session it is.
 * Together they let a sign-out remove the push token a phone registered, when the app's access token has
 * already expired and the bearer-authenticated DELETE is refused.
 */
class SessionClaimTest {

    private static final String SECRET = "unit-test-signing-secret-which-is-long-enough-1234567890";
    private static final String RAW = "presented-refresh-token";

    private RefreshTokenRepository repository;
    private TokenService tokens;
    private AuthCredentials login;

    @BeforeEach
    void setUp() {
        repository = mock(RefreshTokenRepository.class);
        when(repository.save(any(RefreshToken.class))).thenAnswer(call -> call.getArgument(0));
        RefreshTokenRows.behaveLikeTheTable(repository);
        tokens = new TokenService(repository, mock(UserRoleRepository.class), mock(RolePermissionRepository.class),
                mock(UserPermissionRepository.class), SECRET, "buyology-ecommerce-service", 15, 30, true, 120);
        login = new AuthCredentials();
        login.setId(UUID.randomUUID());
        login.setUserId(UUID.randomUUID());
    }

    private static String payload(String jwt) {
        return new String(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]), StandardCharsets.UTF_8);
    }

    private RefreshToken stored(UUID family, String clientType) {
        RefreshToken token = new RefreshToken(login, SecurityUtils.sha256Hex(RAW),
                Instant.now().plus(1, ChronoUnit.DAYS), "device");
        token.setFamilyId(family);
        token.setClientType(clientType);
        token.setSessionStartedAt(Instant.now());
        when(repository.findByToken(SecurityUtils.sha256Hex(RAW))).thenReturn(Optional.of(token));
        return token;
    }

    // ── The claim ────────────────────────────────────────────────────────────

    @Test
    void anAccessTokenNamesTheSessionItWasMintedFor() {
        UUID session = UUID.randomUUID();

        String token = tokens.generateAccessToken(login, "mobile", session);

        assertEquals(session, tokens.getSessionId(token));
        assertEquals("mobile", tokens.getAudience(token), "nothing else about the token changes");
        assertEquals(login.getId(), tokens.getAuthCredentialId(token));
    }

    @Test
    void aTokenMintedWithoutASessionCarriesNoClaimAtAll() {
        String token = tokens.generateAccessToken(login, "web");

        assertNull(tokens.getSessionId(token));
        assertFalse(payload(token).contains("\"sid\""), payload(token));
    }

    @Test
    void anInvalidTokenNamesNoSession() {
        TokenService other = new TokenService(repository, mock(UserRoleRepository.class),
                mock(RolePermissionRepository.class), mock(UserPermissionRepository.class),
                "another-signing-secret-which-is-also-long-enough-0987654321", "buyology-ecommerce-service",
                15, 30, true, 120);

        assertNull(tokens.getSessionId(other.generateAccessToken(login, "mobile", UUID.randomUUID())));
        assertNull(tokens.getSessionId("not-a-jwt"));
    }

    @Test
    void rotationKeepsNamingTheSameSession() {
        UUID family = UUID.randomUUID();
        stored(family, "mobile");

        var rotated = tokens.rotateTokens(RAW, "device", "mobile");

        assertEquals(family, tokens.getSessionId(rotated.signInResponse().getAccessToken()));
    }

    @Test
    void signInMintsTheAccessTokenForTheSessionItStarts() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/auth/signin");
        request.addHeader("X-Client-Type", "mobile");

        ResponseEntity<ApiResponse<SignInResponse>> response = authService().buildSigninResponse(login, request);

        assertEquals(200, response.getStatusCode().value());
        ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
        verify(repository).save(saved.capture());
        assertNotNull(saved.getValue().getFamilyId());
        assertEquals(saved.getValue().getFamilyId(),
                tokens.getSessionId(response.getBody().getData().getAccessToken()));
    }

    /** AuthService on mocks, with the real token service: a customer sign-in, two-factor off. */
    private AuthService authService() throws Exception {
        Constructor<?> ctor = AuthService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        Object[] arguments = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            arguments[i] = types[i] == TokenService.class ? tokens
                    : types[i] == boolean.class ? (Object) false
                    : types[i] == int.class ? (Object) 0
                    : types[i] == long.class ? (Object) 0L
                    : types[i] == String.class ? ""
                    : mock(types[i]);
        }
        return (AuthService) ctor.newInstance(arguments);
    }

    // ── Whose session a refresh cookie is ───────────────────────────────────

    @Test
    void aRefreshTokenSaysWhoseSessionItIs() {
        UUID family = UUID.randomUUID();
        stored(family, "mobile");

        var owner = tokens.sessionOf(RAW).orElseThrow();

        assertEquals(login.getUserId(), owner.userId());
        assertEquals(family, owner.sessionId());
        assertEquals("mobile", owner.clientType());
        assertTrue(owner.live());
    }

    @Test
    void aMerelyRotatedTokenIsStillALiveSession() {
        stored(UUID.randomUUID(), "mobile").revoke(RevokeReason.ROTATED);

        assertTrue(tokens.sessionOf(RAW).orElseThrow().live());
    }

    @Test
    void aSessionEndedOnPurposeOrExpiredIsNotLive() {
        for (RevokeReason ended : new RevokeReason[]{RevokeReason.LOGOUT, RevokeReason.PASSWORD_RESET,
                RevokeReason.ADMIN_ACTION, RevokeReason.REPLAY}) {
            stored(UUID.randomUUID(), "mobile").revoke(ended);
            assertFalse(tokens.sessionOf(RAW).orElseThrow().live(), ended.name());
        }
        stored(UUID.randomUUID(), "mobile").setExpiresAt(Instant.now().minusSeconds(1));
        assertFalse(tokens.sessionOf(RAW).orElseThrow().live(), "expired");
    }

    @Test
    void lookingUpChangesNothing() {
        RefreshToken token = stored(UUID.randomUUID(), "mobile");

        tokens.sessionOf(RAW);

        assertFalse(token.isRevoked());
        verify(repository, never()).save(any());
        verify(repository, never()).revokeFamily(any(), any(), any());
    }

    @Test
    void anUnknownOrMissingTokenIsNobodysSession() {
        assertTrue(tokens.sessionOf("unknown").isEmpty());
        assertTrue(tokens.sessionOf("").isEmpty());
        assertTrue(tokens.sessionOf(null).isEmpty());
    }
}
