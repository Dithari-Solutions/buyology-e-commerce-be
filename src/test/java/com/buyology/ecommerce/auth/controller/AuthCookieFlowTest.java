package com.buyology.ecommerce.auth.controller;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.RefreshToken;
import com.buyology.ecommerce.auth.domain.RefreshToken.RevokeReason;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.auth.service.AppleOAuthService;
import com.buyology.ecommerce.auth.service.AuthService;
import com.buyology.ecommerce.auth.service.FacebookOAuthService;
import com.buyology.ecommerce.auth.service.GoogleOAuthService;
import com.buyology.ecommerce.auth.service.SnapchatOAuthService;
import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.infrastructure.config.SecurityConfig;
import com.buyology.ecommerce.notification.service.PushTokenService;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityFilterAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.ServletWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Sign-out, with a real cookie jar over a real socket.
 *
 * <p>The refresh cookie has {@code Path=/auth/refresh}, so a browser never sends it to
 * {@code /auth/logout}: that endpoint found no token, revoked nothing and still cleared the browser's
 * copy, so sign-out looked fine while a copied token stayed good for 30 days. Only a jar that applies the
 * path can show that, which is why this goes through {@link CookieManager} and not hand-set headers.
 * {@code /auth/refresh/logout} sits inside the cookie's path. The tokens are real, and the repository is
 * an in-memory map following the same rules as the queries.
 */
@SpringBootTest(classes = AuthCookieFlowTest.App.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "app.cors.allowed-origins=https://dashboard.buyology.online")
class AuthCookieFlowTest {

    private static final String SECRET = "unit-test-signing-secret-which-is-long-enough-1234567890";
    private static final String DASHBOARD = "https://dashboard.buyology.online";
    private static final String STOREFRONT = "https://buyology.online";

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({PropertyPlaceholderAutoConfiguration.class,
            ServletWebServerFactoryAutoConfiguration.class, DispatcherServletAutoConfiguration.class,
            WebMvcAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class,
            JacksonAutoConfiguration.class, SecurityAutoConfiguration.class, SecurityFilterAutoConfiguration.class})
    @Import(SecurityConfig.class)
    static class App {
        final Map<String, RefreshToken> rows = new ConcurrentHashMap<>();

        @Bean Map<String, RefreshToken> rows() { return rows; }

        @Bean RefreshTokenRepository refreshTokenRepository() {
            RefreshTokenRepository repository = mock(RefreshTokenRepository.class);
            when(repository.save(any(RefreshToken.class))).thenAnswer(call -> {
                RefreshToken token = call.getArgument(0);
                rows.put(token.getToken(), token);
                return token;
            });
            when(repository.findByToken(any())).thenAnswer(call -> Optional.ofNullable(rows.get(call.<String>getArgument(0))));
            com.buyology.ecommerce.auth.service.RefreshTokenRows.behaveLikeTheTable(repository);
            when(repository.revokeFamily(any(), any(), any())).thenAnswer(call -> {
                UUID family = call.getArgument(0);
                RevokeReason reason = call.getArgument(1);
                rows.values().stream().filter(row -> family.equals(row.getFamilyId())).forEach(row -> row.revoke(reason));
                return 1;
            });
            return repository;
        }

        @Bean TokenService tokenService(RefreshTokenRepository refreshTokens) {
            return new TokenService(refreshTokens, mock(UserRoleRepository.class), mock(RolePermissionRepository.class),
                    mock(UserPermissionRepository.class), SECRET, "buyology-ecommerce-service", 15, 30, false, 120);
        }

        @Bean AuthService authService() { return mock(AuthService.class); }
        @Bean PushTokenService pushTokenService() { return mock(PushTokenService.class); }
        @Bean AuthController authController(AuthService auth, TokenService tokens, PushTokenService pushTokens) {
            return new AuthController(auth, mock(GoogleOAuthService.class), mock(AppleOAuthService.class),
                    mock(FacebookOAuthService.class), mock(SnapchatOAuthService.class), tokens, pushTokens);
        }
        @Bean AuthCredentialRepository authCredentialRepository() { return mock(AuthCredentialRepository.class); }
        @Bean UserRepository userRepository() { return mock(UserRepository.class); }
        @Bean UserRoleRepository userRoleRepository() { return mock(UserRoleRepository.class); }
        @Bean RolePermissionRepository rolePermissionRepository() { return mock(RolePermissionRepository.class); }
        @Bean UserPermissionRepository userPermissionRepository() { return mock(UserPermissionRepository.class); }
    }

    @LocalServerPort int port;
    @Autowired AuthService authService;
    @Autowired TokenService tokens;
    @Autowired Map<String, RefreshToken> rows;
    @Autowired PushTokenService pushTokens;

    private final CookieManager jar = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    private final HttpClient browser = HttpClient.newBuilder().cookieHandler(jar).build();
    private final HttpClient noJar = HttpClient.newHttpClient();
    private final AuthCredentials login = new AuthCredentials();

    @BeforeEach
    void signInThroughTheRealCookiePath() {
        rows.clear();
        clearInvocations(pushTokens);
        login.setId(UUID.randomUUID());
        login.setUserId(UUID.randomUUID());
        // doAnswer: the mock outlives each test, and when(...) would call the previous test's answer.
        doAnswer(call -> issueSession(
                call.<jakarta.servlet.http.HttpServletRequest>getArgument(1).getHeader("X-Client-Type")))
                .when(authService).signin(any(), any());
    }

    /** What AuthService.buildSigninResponse does with tokens, without its account checks. */
    private ResponseEntity<ApiResponse<String>> issueSession(String clientType) {
        var issued = tokens.generateRefreshToken(login, "device", clientType);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, tokens.buildRefreshTokenCookieString(issued.rawValue(), clientType))
                .body(new ApiResponse<>(200, "Signin successful", "ok"));
    }

    private HttpRequest.Builder post(String path, String clientType) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Client-Type", clientType)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"email\":\"a@example.com\",\"password\":\"x\"}"));
    }

    private static int send(HttpClient client, HttpRequest.Builder request) throws Exception {
        return client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private void signIn(String clientType) throws Exception {
        assertEquals(200, send(browser, post("/auth/signin", clientType)));
    }

    /** The token value in the jar, as whoever copied the cookie would have it. */
    private String copiedCookie() {
        return jar.getCookieStore().getCookies().get(0).toString();
    }

    private RefreshToken theOnlyRow() {
        assertEquals(1, rows.size());
        return rows.values().iterator().next();
    }

    @Test
    void theOldEndpointNeverSeesTheCookieWhichIsTheBug() throws Exception {
        signIn("web");

        assertEquals(200, send(browser, post("/auth/logout", "web")));

        assertFalse(theOnlyRow().isRevoked(), "the cookie's path keeps it away from /auth/logout");
    }

    @Test
    void theNewEndpointRevokesTheSessionItIsSent() throws Exception {
        signIn("web");
        String copied = copiedCookie();

        assertEquals(200, send(browser, post("/auth/refresh/logout", "web")));

        assertTrue(theOnlyRow().isRevoked());
        assertEquals(RevokeReason.LOGOUT, theOnlyRow().getRevokeReason());
        assertEquals(List.of(), jar.getCookieStore().getCookies(), "the browser's copy is cleared too");

        // Whoever copied the cookie gets nothing from it now, and the grace does not apply.
        assertEquals(401, send(noJar, post("/auth/refresh", "web").header("Cookie", copied)));
    }

    @Test
    void signingOutEndsTokensRotatedOutOfTheSameSessionToo() throws Exception {
        signIn("web");
        String firstCookie = copiedCookie();
        assertEquals(200, send(browser, post("/auth/refresh", "web")));
        assertEquals(2, rows.size());

        assertEquals(200, send(browser, post("/auth/refresh/logout", "web")));

        assertTrue(rows.values().stream().allMatch(RefreshToken::isRevoked));
        assertEquals(401, send(noJar, post("/auth/refresh", "web").header("Cookie", firstCookie)),
                "a token rotated seconds ago must not outlive the sign-out inside its grace");
    }

    @Test
    void aSecondDeviceStaysSignedIn() throws Exception {
        signIn("web");
        CookieManager otherJar = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient otherDevice = HttpClient.newBuilder().cookieHandler(otherJar).build();
        assertEquals(200, send(otherDevice, post("/auth/signin", "web")));

        assertEquals(200, send(browser, post("/auth/refresh/logout", "web")));

        assertEquals(200, send(otherDevice, post("/auth/refresh", "web")));
    }

    @Test
    void aStorefrontSignOutLeavesTheDashboardSessionAlone() throws Exception {
        // Only the dashboard's cookie exists here, and the browser now sends it to this path. Falling
        // back to it, as the refresh does, would end the admin's session from a shopper's sign-out.
        signIn("dashboard");

        assertEquals(200, send(browser, post("/auth/refresh/logout", "web")));

        assertFalse(theOnlyRow().isRevoked());
    }

    @Test
    void theDashboardSignsOutOfItsOwnSession() throws Exception {
        signIn("dashboard");

        assertEquals(200, send(browser, post("/auth/refresh/logout", "dashboard").header("Origin", DASHBOARD)));

        assertTrue(theOnlyRow().isRevoked());
    }

    @Test
    void aPageThatIsNotTheDashboardCannotSpeakForIt() throws Exception {
        signIn("dashboard");

        assertEquals(403, send(browser, post("/auth/refresh/logout", "dashboard").header("Origin", STOREFRONT)));

        assertFalse(theOnlyRow().isRevoked());
        assertEquals(1, jar.getCookieStore().getCookies().size(), "and it does not get to clear the cookie");
    }

    @Test
    void aDashboardCookieCannotBeRefreshedFromTheStorefront() throws Exception {
        // The cookie fallback, which is the other half of the finding: the storefront has no cookie of
        // its own here, so the refresh reaches for the dashboard's.
        signIn("dashboard");
        RefreshToken session = theOnlyRow();

        // A storefront refresh no longer reaches for the dashboard's cookie at all, and a storefront page
        // that claims to be the dashboard is refused outright.
        assertEquals(401, send(browser, post("/auth/refresh", "web").header("Origin", STOREFRONT)));
        assertEquals(403, send(browser, post("/auth/refresh", "dashboard").header("Origin", STOREFRONT)));

        assertFalse(session.isRevoked(), "the attempt must leave the real session working");
        assertEquals(200, send(browser, post("/auth/refresh", "dashboard").header("Origin", DASHBOARD)));
    }

    @Test
    void aStorefrontRefreshNeverUsesTheDashboardCookie() throws Exception {
        // Even with no Origin at all: the fallback from the storefront's slot to the dashboard's is gone.
        signIn("dashboard");

        assertEquals(401, send(browser, post("/auth/refresh", "web")));

        assertEquals(1, rows.size(), "nothing was rotated");
        assertFalse(theOnlyRow().isRevoked());
    }

    @Test
    void anotherSiteOnTheCorsListCannotRefreshADashboardSession() throws Exception {
        // business.buyology.online is on the CORS list (a built-in), but it is not a dashboard host.
        signIn("dashboard");

        assertEquals(403, send(browser, post("/auth/refresh", "dashboard")
                .header("Origin", "https://business.buyology.online")));

        assertFalse(theOnlyRow().isRevoked());
    }

    @Test
    void aSiteOffTheAllowlistIsStoppedBeforeTheController() throws Exception {
        // A cross-site form can post here without a preflight, and this path now receives the cookie.
        signIn("web");

        assertEquals(403, send(browser, post("/auth/refresh/logout", "web").header("Origin", "https://evil.example")));

        assertFalse(theOnlyRow().isRevoked());
    }

    @Test
    void signingOutWithNoSessionIsStillFine() throws Exception {
        assertEquals(200, send(browser, post("/auth/refresh/logout", "web")));
        assertEquals(200, send(browser, post("/auth/logout", "web")));
        verifyNoInteractions(pushTokens);
    }

    // ── What the session left on the phone ───────────────────────────────────

    @Test
    void anAppSignOutRemovesThePushTokenOfItsSessionWithNoAccessTokenAtAll() throws Exception {
        // What the app sends at sign-out: the refresh cookie, X-Client-Type mobile, and no bearer, because
        // its access token may well have expired. The push DELETE it also sends is refused in that case.
        signIn("mobile");
        RefreshToken session = theOnlyRow();

        assertEquals(200, send(browser, post("/auth/refresh/logout", "mobile")));

        assertTrue(session.isRevoked());
        verify(pushTokens).forgetSession(login.getUserId(), session.getFamilyId(), true, true);
    }

    @Test
    void aSessionRotatedSinceSignInIsStillTheSameSession() throws Exception {
        signIn("mobile");
        java.util.UUID family = theOnlyRow().getFamilyId();
        assertEquals(200, send(browser, post("/auth/refresh", "mobile")));

        assertEquals(200, send(browser, post("/auth/refresh/logout", "mobile")));

        verify(pushTokens).forgetSession(login.getUserId(), family, true, true);
    }

    @Test
    void theSessionItselfSaysItIsTheAppsEvenWhenTheHeaderDoesNot() throws Exception {
        signIn("mobile");

        assertEquals(200, send(browser, post("/auth/refresh/logout", "web")));

        verify(pushTokens).forgetSession(any(), any(), org.mockito.ArgumentMatchers.eq(true), anyBoolean());
    }

    @Test
    void aStorefrontSignOutIsNotAnAppOne() throws Exception {
        signIn("web");
        RefreshToken session = theOnlyRow();

        assertEquals(200, send(browser, post("/auth/refresh/logout", "web")));

        verify(pushTokens).forgetSession(login.getUserId(), session.getFamilyId(), false, true);
    }

    @Test
    void aCopyOfASessionThatAlreadyEndedOnlyReachesThatSessionsOwnTokens() throws Exception {
        signIn("mobile");
        RefreshToken session = theOnlyRow();
        String copied = copiedCookie();
        assertEquals(200, send(browser, post("/auth/refresh/logout", "mobile")));
        clearInvocations(pushTokens);

        assertEquals(200, send(noJar, post("/auth/refresh/logout", "mobile").header("Cookie", copied)));

        // Not live: it may remove what that session registered, never the account's other phones.
        verify(pushTokens).forgetSession(login.getUserId(), session.getFamilyId(), true, false);
    }

    @Test
    void aFailedCleanUpNeverFailsTheSignOut() throws Exception {
        signIn("mobile");
        doAnswer(call -> { throw new IllegalStateException("database down"); })
                .when(pushTokens).forgetSession(any(), any(), anyBoolean(), anyBoolean());
        try {
            assertEquals(200, send(browser, post("/auth/refresh/logout", "mobile")));
            assertTrue(theOnlyRow().isRevoked());
            assertEquals(List.of(), jar.getCookieStore().getCookies());
        } finally {
            org.mockito.Mockito.reset(pushTokens);
        }
    }

    @Test
    void aSessionThatCannotBeReadStillSignsOut() throws Exception {
        // Reading whose session it is touches the login row; if that fails, the sign-out still happens.
        signIn("mobile");
        theOnlyRow().setAuthCredential(null);

        assertEquals(200, send(browser, post("/auth/refresh/logout", "mobile")));

        assertTrue(theOnlyRow().isRevoked());
        assertEquals(List.of(), jar.getCookieStore().getCookies());
        verifyNoInteractions(pushTokens);
    }

    @Test
    void theOldAddressNeverSeesTheCookieSoItForgetsNothing() throws Exception {
        signIn("mobile");

        assertEquals(200, send(browser, post("/auth/logout", "mobile")));

        verify(pushTokens, never()).forgetSession(any(), any(), anyBoolean(), anyBoolean());
    }

}
