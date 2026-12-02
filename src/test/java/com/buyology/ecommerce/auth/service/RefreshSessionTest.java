package com.buyology.ecommerce.auth.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.RefreshToken;
import com.buyology.ecommerce.auth.domain.RefreshToken.RevokeReason;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRevocation;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.*;

/**
 * What ends a session, and what the reuse grace is allowed to cover.
 *
 * <p>The grace exists so a page's parallel refreshes do not sign the user out, and it used to apply to
 * every revoked token, because a token revoked by a password reset looked exactly like one that had just
 * been rotated. Someone holding a copied cookie who refreshed within the grace of a reset simply kept the
 * account. It now applies to rotation alone.
 */
class RefreshSessionTest {

    private static final String SECRET = "unit-test-signing-secret-which-is-long-enough-1234567890";
    private static final long GRACE_SECONDS = 120;
    private static final long TOKEN_DAYS = 30;
    private static final String RAW = "presented-refresh-token";

    private RefreshTokenRepository repository;
    private TokenService service;
    private AuthCredentials credential;

    @BeforeEach
    void setUp() {
        repository = mock(RefreshTokenRepository.class);
        when(repository.save(any(RefreshToken.class))).thenAnswer(call -> call.getArgument(0));
        RefreshTokenRows.behaveLikeTheTable(repository);
        service = new TokenService(repository, mock(UserRoleRepository.class), mock(RolePermissionRepository.class),
                mock(UserPermissionRepository.class), SECRET, "buyology-ecommerce-service", 15, TOKEN_DAYS, true,
                GRACE_SECONDS);
        credential = new AuthCredentials();
        credential.setId(UUID.randomUUID());
        credential.setUserId(UUID.randomUUID());
    }

    private RefreshToken stored() {
        RefreshToken token = new RefreshToken(credential, SecurityUtils.sha256Hex(RAW),
                Instant.now().plus(1, ChronoUnit.DAYS), "device");
        when(repository.findByToken(SecurityUtils.sha256Hex(RAW))).thenReturn(Optional.of(token));
        return token;
    }

    private RefreshToken storedInFamily(UUID family) {
        RefreshToken token = stored();
        token.setFamilyId(family);
        token.setSessionStartedAt(Instant.now().minus(1, ChronoUnit.DAYS));
        return token;
    }

    private RefreshToken lastSaved() {
        ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
        verify(repository, atLeastOnce()).save(saved.capture());
        return saved.getValue();
    }

    private void rotate() {
        service.rotateTokens(RAW, "device", "web");
    }

    // ── Which revocations the grace covers ───────────────────────────────────────────────────────

    @Test
    void aTokenRevokedByAPasswordResetGetsNoGrace() {
        RefreshToken token = stored();
        token.revoke(RevokeReason.PASSWORD_RESET);

        assertThrows(SecurityException.class, this::rotate);
        verify(repository, never()).save(any());
    }

    @Test
    void aTokenRevokedBySignOutGetsNoGrace() {
        RefreshToken token = stored();
        token.revoke(RevokeReason.LOGOUT);

        assertThrows(SecurityException.class, this::rotate);
    }

    @Test
    void aTokenRevokedByStaffGetsNoGrace() {
        RefreshToken token = stored();
        token.revoke(RevokeReason.ADMIN_ACTION);

        assertThrows(SecurityException.class, this::rotate);
    }

    @Test
    void aTokenRotatedSecondsAgoStillGetsTheGrace() {
        stored().revoke(RevokeReason.ROTATED);

        assertDoesNotThrow(this::rotate, "a page's parallel refreshes must not sign the user out");
    }

    @Test
    void aTokenRevokedBeforeReasonsWereRecordedKeepsTheGraceItHad() {
        // A rolling deploy puts old replicas beside new ones, and they write no reason. Treating those
        // rows as refused would sign out everybody who refreshed in that window.
        RefreshToken token = stored();
        token.setRevoked(true);
        token.setUpdatedAt(Instant.now());

        assertDoesNotThrow(this::rotate);
    }

    // ── Sessions ─────────────────────────────────────────────────────────────────────────────────

    @Test
    void aSignInStartsANewSession() {
        var first = service.generateRefreshToken(credential, "device", "web").token();
        var second = service.generateRefreshToken(credential, "device", "web").token();

        assertNotNull(first.getFamilyId());
        assertNotNull(first.getSessionStartedAt());
        assertNotEquals(first.getFamilyId(), second.getFamilyId());
    }

    @Test
    void rotationStaysInsideTheSession() {
        UUID family = UUID.randomUUID();
        RefreshToken parent = storedInFamily(family);

        rotate();

        RefreshToken child = lastSaved();
        assertNotSame(parent, child);
        assertEquals(family, child.getFamilyId());
        assertEquals(parent.getSessionStartedAt(), child.getSessionStartedAt());
    }

    @Test
    void aTokenFromBeforeSessionsExistedStartsOneWhenItIsNextRotated() {
        RefreshToken legacy = stored();
        assertNull(legacy.getFamilyId());

        rotate();

        RefreshToken child = lastSaved();
        assertNotNull(child.getFamilyId());
        assertEquals(child.getFamilyId(), legacy.getFamilyId(), "a replay of the old token must find the session");
        assertEquals(legacy.getCreatedAt(), child.getSessionStartedAt());
    }

    @Test
    void aReplayOutsideTheGraceEndsTheWholeSession() {
        UUID family = UUID.randomUUID();
        RefreshToken token = storedInFamily(family);
        token.revoke(RevokeReason.ROTATED);
        token.setUpdatedAt(Instant.now().minusSeconds(GRACE_SECONDS + 60));

        assertThrows(SecurityException.class, this::rotate);

        verify(repository, atLeastOnce()).revokeFamily(eq(family), eq(RevokeReason.REPLAY), any(Instant.class));
    }

    @Test
    void aReplayInsideTheGraceDoesNotEndTheSession() {
        storedInFamily(UUID.randomUUID()).revoke(RevokeReason.ROTATED);

        rotate();

        verify(repository, never()).revokeFamily(any(), any(), any());
    }

    @Test
    void aReplayOfATokenWithNoSessionIsSimplyRefused() {
        RefreshToken token = stored();
        token.revoke(RevokeReason.ROTATED);
        token.setUpdatedAt(Instant.now().minusSeconds(GRACE_SECONDS + 60));

        assertThrows(SecurityException.class, this::rotate);

        verify(repository, never()).revokeFamily(any(), any(), any());
    }

    @Test
    void aSessionCannotBeRenewedPastItsMaximumAge() {
        ReflectionTestUtils.setField(service, "refreshSessionMaxAgeDays", 90L);
        RefreshToken parent = storedInFamily(UUID.randomUUID());
        parent.setSessionStartedAt(Instant.now().minus(80, ChronoUnit.DAYS));

        rotate();

        Instant ceiling = parent.getSessionStartedAt().plus(90, ChronoUnit.DAYS);
        assertEquals(ceiling, lastSaved().getExpiresAt(), "ten days left, whatever the usual 30 would give");
    }

    @Test
    void aSessionWellInsideItsAgeStillGetsTheUsualLifetime() {
        ReflectionTestUtils.setField(service, "refreshSessionMaxAgeDays", 90L);
        storedInFamily(UUID.randomUUID()).setSessionStartedAt(Instant.now().minus(10, ChronoUnit.DAYS));

        rotate();

        Duration lifetime = Duration.between(Instant.now(), lastSaved().getExpiresAt());
        assertTrue(lifetime.toDays() >= TOKEN_DAYS - 1, "was " + lifetime);
    }

    @Test
    void zeroMeansNoMaximumAge() {
        ReflectionTestUtils.setField(service, "refreshSessionMaxAgeDays", 0L);
        storedInFamily(UUID.randomUUID()).setSessionStartedAt(Instant.now().minus(4000, ChronoUnit.DAYS));

        rotate();

        assertTrue(Duration.between(Instant.now(), lastSaved().getExpiresAt()).toDays() >= TOKEN_DAYS - 1);
    }

    // ── What lands in the middle of a rotation ───────────────────────────────────────────────────
    //
    // A rotation reads, then writes, with nothing held between. Here the table moves on after the read,
    // so the object the service holds no longer says what the row says.

    /** What the table answers once something else has ended the token after it was read. */
    private void endedAfterTheRead(RevokeReason reason) {
        doReturn(0).when(repository).claimForRotation(any(), any(), any(), any());
        doReturn(Optional.of(new RefreshTokenRevocation(reason, Instant.now()))).when(repository).findRevocation(any());
    }

    @Test
    void aPasswordResetLandingAfterTheReadEndsTheRefresh() {
        storedInFamily(UUID.randomUUID());
        endedAfterTheRead(RevokeReason.PASSWORD_RESET);

        assertThrows(SecurityException.class, this::rotate);

        verify(repository, never()).save(any());
    }

    @Test
    void aSignOutLandingAfterTheReadEndsTheRefresh() {
        storedInFamily(UUID.randomUUID());
        endedAfterTheRead(RevokeReason.LOGOUT);

        assertThrows(SecurityException.class, this::rotate);

        verify(repository, never()).save(any());
    }

    @Test
    void aRotationNeverWritesItsOwnReasonOverWhateverIsOnTheRow() {
        RefreshToken token = storedInFamily(UUID.randomUUID());

        rotate();

        verify(repository, never()).save(same(token));
    }

    @Test
    void aParallelRefreshThatLosesTheClaimStillGetsTheGrace() {
        // One page load, several calls, one cookie: losing to its own sibling must not sign anyone out.
        storedInFamily(UUID.randomUUID());
        endedAfterTheRead(RevokeReason.ROTATED);

        assertDoesNotThrow(this::rotate);
    }

    @Test
    void aSignOutLandingWhileTheNewTokenIsWrittenEndsThatTokenToo() {
        UUID family = UUID.randomUUID();
        storedInFamily(family);
        // The sign-out's bulk update cannot see a token that has not been written yet.
        doAnswer(call -> {
            doReturn(Optional.of(new RefreshTokenRevocation(RevokeReason.LOGOUT, Instant.now())))
                    .when(repository).findRevocation(any());
            return call.getArgument(0);
        }).when(repository).save(any(RefreshToken.class));

        assertThrows(SecurityException.class, this::rotate);

        verify(repository, atLeastOnce()).revokeFamily(eq(family), eq(RevokeReason.LOGOUT), any(Instant.class));
    }

    @Test
    void signingOutEndsTheSessionTwiceSoARotationInFlightCannotSlipBetween() {
        UUID family = UUID.randomUUID();
        storedInFamily(family);

        service.revokeRefreshToken(RAW);

        verify(repository, times(2)).revokeFamily(eq(family), eq(RevokeReason.LOGOUT), any(Instant.class));
    }

    @Test
    void aTokenIssuedBeforeAPasswordResetCannotRotateEvenIfItLooksLive() {
        // What a rotation in flight during the reset leaves behind: revoked by nothing, and of no use.
        RefreshToken survivor = storedInFamily(UUID.randomUUID());
        survivor.setTokenVersion(0);
        credential.setTokenVersion(1);

        assertThrows(SecurityException.class, this::rotate);

        verify(repository, never()).claimForRotation(any(), any(), any(), any());
        verify(repository, never()).save(any());
    }

    @Test
    void theNewTokenCarriesTheVersionReadBeforeTheClaim() {
        // The reset lands after the claim: the new token must keep the old number, or it would outlive it.
        RefreshToken parent = storedInFamily(UUID.randomUUID());
        parent.setTokenVersion(3);
        credential.setTokenVersion(3);
        doAnswer(call -> {
            credential.setTokenVersion(4);
            return 1;
        }).when(repository).claimForRotation(any(), any(), any(), any());

        rotate();

        assertEquals(3, lastSaved().getTokenVersion());
    }

    @Test
    void aSignInRecordsTheLoginsVersion() {
        credential.setTokenVersion(5);

        assertEquals(5, service.generateRefreshToken(credential, "device", "web").token().getTokenVersion());
    }

    @Test
    void aTokenFromBeforeVersionsWereRecordedStillRotatesAndJoinsIn() {
        // Everyone signed in at deploy time, and everything the previous image issues during it.
        RefreshToken legacy = storedInFamily(UUID.randomUUID());
        assertNull(legacy.getTokenVersion());
        credential.setTokenVersion(2);

        assertDoesNotThrow(this::rotate);

        assertEquals(2, lastSaved().getTokenVersion());
    }

    // ── Sign-out ─────────────────────────────────────────────────────────────────────────────────

    @Test
    void signingOutEndsTheWholeSession() {
        UUID family = UUID.randomUUID();
        storedInFamily(family);

        service.revokeRefreshToken(RAW);

        verify(repository, atLeastOnce()).revokeFamily(eq(family), eq(RevokeReason.LOGOUT), any(Instant.class));
    }

    @Test
    void signingOutWithATokenFromBeforeSessionsExistedRevokesThatToken() {
        RefreshToken legacy = stored();

        service.revokeRefreshToken(RAW);

        assertTrue(legacy.isRevoked());
        assertEquals(RevokeReason.LOGOUT, legacy.getRevokeReason());
    }

    @Test
    void signingOutWithATokenAlreadyEndedDoesNoFurtherWork() {
        RefreshToken ended = storedInFamily(UUID.randomUUID());
        ended.revoke(RevokeReason.PASSWORD_RESET);

        service.revokeRefreshToken(RAW);

        verify(repository, never()).revokeFamily(any(), any(), any());
    }

    // ── Dashboard sessions and the Origin they are refreshed from ────────────────────────────────

    private RefreshToken dashboardSession() {
        RefreshToken token = stored();
        token.setClientType("dashboard");
        return token;
    }

    @Test
    void aDashboardSessionCannotBeRefreshedFromACustomerSite() {
        RefreshToken token = dashboardSession();

        for (String origin : new String[]{"https://buyology.online", "https://business.buyology.online",
                "https://in.buyology.online", "https://web.buyology.online"}) {
            assertThrows(SecurityException.class, () -> service.rotateTokens(RAW, "device", "web", origin), origin);
        }

        assertFalse(token.isRevoked(), "a refused attempt must not cost the real dashboard its session");
        verify(repository, never()).save(any());
    }

    @Test
    void theClientTypeHeaderCannotTalkAroundTheCheck() {
        dashboardSession();

        assertThrows(SecurityException.class,
                () -> service.rotateTokens(RAW, "device", "dashboard", "https://buyology.online"));
    }

    @Test
    void aSessionFromBeforeClientTypeWasStoredIsJudgedByWhatItClaims() {
        stored();

        assertThrows(SecurityException.class,
                () -> service.rotateTokens(RAW, "device", "dashboard", "https://buyology.online"));
    }

    @Test
    void theDashboardRefreshesFromItsOwnOrigin() {
        dashboardSession();

        assertDoesNotThrow(() -> service.rotateTokens(RAW, "device", "dashboard", "https://dashboard.buyology.online"));
    }

    @Test
    void aRefreshWithNoOriginIsNotABrowserPageAndIsAllowed() {
        // Every browser sends Origin on a POST and a page script cannot remove it, so its absence means
        // no page is involved. Refusing it would only break non-browser callers.
        dashboardSession();

        assertDoesNotThrow(() -> service.rotateTokens(RAW, "device", "dashboard", null));
    }

    @Test
    void anExplicitListIsTheWholeAnswerWhenConfigured() {
        ReflectionTestUtils.setField(service, "dashboardAllowedOrigins",
                "https://dashboard.buyology.online, https://admin.buyology.online/");

        assertTrue(service.isDashboardOrigin("https://dashboard.buyology.online"));
        assertTrue(service.isDashboardOrigin("https://admin.buyology.online"));
        assertFalse(service.isDashboardOrigin("https://somewhere-else.buyology.online"));
        assertFalse(service.isDashboardOrigin("https://buyology.online"));
    }

    @Test
    void withNoListOnlyTheDashboardHostsCount() {
        // Blank used to mean "every CORS origin except the customer sites", which let any other site on the
        // CORS list (a Dithari store, a partner site) mint a staff token. It now means the dashboard hosts.
        for (String origin : TokenService.DEFAULT_DASHBOARD_ORIGINS) {
            assertTrue(service.isDashboardOrigin(origin), origin);
        }
        assertTrue(service.isDashboardOrigin("https://Dashboard.Buyology.Online/"));
        for (String origin : new String[]{"https://dithari.com", "https://v2.dithari.com", "https://partner.example",
                "https://buyology.online", "https://business.buyology.online", "null"}) {
            assertFalse(service.isDashboardOrigin(origin), origin);
        }
    }

    @Test
    void withNoListTheConfiguredDashboardAddressCountsToo() {
        // So a development or staging stack, whose dashboard is at its own address, keeps working.
        ReflectionTestUtils.setField(service, "dashboardBaseUrl", "http://localhost:5173/login");

        assertTrue(service.isDashboardOrigin("http://localhost:5173"));
        assertFalse(service.isDashboardOrigin("http://localhost:3000"));
    }

    @Test
    void aRefusedOriginIsReportedAsSuchAndNotAsASignOut() {
        dashboardSession();

        assertThrows(TokenService.DashboardOriginRefusedException.class,
                () -> service.rotateTokens(RAW, "device", "dashboard", "https://dithari.com"));
    }

    // ── The dashboard's absolute session limit ───────────────────────────────────────────────────

    @Test
    void aDashboardSessionEndsTwelveHoursAfterSignInHoweverOftenItRefreshes() {
        RefreshToken token = dashboardSession();
        token.setFamilyId(UUID.randomUUID());
        token.setSessionStartedAt(Instant.now().minus(13, ChronoUnit.HOURS));

        SecurityException refused = assertThrows(SecurityException.class,
                () -> service.rotateTokens(RAW, "device", "dashboard", "https://dashboard.buyology.online"));
        assertFalse(refused instanceof TokenService.DashboardOriginRefusedException);
        verify(repository, never()).save(any());
    }

    @Test
    void aDashboardRotationKeepsTheSessionStartAndIsCappedByIt() {
        RefreshToken token = dashboardSession();
        token.setFamilyId(UUID.randomUUID());
        Instant started = Instant.now().minus(11, ChronoUnit.HOURS);
        token.setSessionStartedAt(started);

        service.rotateTokens(RAW, "device", "dashboard", "https://dashboard.buyology.online");

        RefreshToken next = lastSaved();
        assertEquals(started, next.getSessionStartedAt(), "rotation must not restart the clock");
        assertEquals(started.plus(12, ChronoUnit.HOURS), next.getExpiresAt());
    }

    @Test
    void aDashboardSignInLastsAtMostTheLimit() {
        TokenService.IssuedRefreshToken issued = service.generateRefreshToken(credential, "device", "dashboard");

        Duration lifetime = Duration.between(issued.token().getSessionStartedAt(), issued.token().getExpiresAt());
        assertEquals(Duration.ofHours(12), lifetime);
    }

    @Test
    void theDashboardLimitIsConfigurableAndZeroTurnsItOff() {
        ReflectionTestUtils.setField(service, "dashboardSessionMaxAgeHours", 0L);
        RefreshToken token = dashboardSession();
        token.setFamilyId(UUID.randomUUID());
        token.setSessionStartedAt(Instant.now().minus(13, ChronoUnit.HOURS));

        assertDoesNotThrow(() -> service.rotateTokens(RAW, "device", "dashboard", "https://dashboard.buyology.online"));
    }

    @Test
    void theDashboardLimitDoesNotTouchStorefrontSessions() {
        RefreshToken token = stored();
        token.setClientType("web");
        token.setFamilyId(UUID.randomUUID());
        token.setSessionStartedAt(Instant.now().minus(13, ChronoUnit.HOURS));

        service.rotateTokens(RAW, "device", "web", "https://buyology.online");

        assertTrue(Duration.between(Instant.now(), lastSaved().getExpiresAt()).toDays() >= TOKEN_DAYS - 1);
    }

    @Test
    void aStorefrontSessionIsNotAffectedByTheDashboardRule() {
        RefreshToken token = stored();
        token.setClientType("web");

        assertDoesNotThrow(() -> service.rotateTokens(RAW, "device", "web", "https://buyology.online"));
    }

    // ── Access tokens ────────────────────────────────────────────────────────────────────────────

    @Test
    void anAccessTokenCarriesTheVersionOfItsLogin() {
        credential.setTokenVersion(3);

        assertEquals(3, service.getTokenVersion(service.generateAccessToken(credential, "web")));
    }

    @Test
    void aTokenIssuedBeforeVersionsExistedReadsAsVersionZero() {
        // What keeps the rollout from signing anybody out: they match a login that was never bumped.
        String legacy = io.jsonwebtoken.Jwts.builder()
                .issuer("buyology-ecommerce-service")
                .subject(credential.getId().toString())
                .expiration(java.util.Date.from(Instant.now().plusSeconds(600)))
                .signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(
                        SECRET.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .compact();

        assertEquals(0, service.getTokenVersion(legacy));
        assertEquals(0, new AuthCredentials().getTokenVersion());
    }
}
