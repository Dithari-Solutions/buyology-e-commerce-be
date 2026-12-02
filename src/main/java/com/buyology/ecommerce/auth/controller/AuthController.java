package com.buyology.ecommerce.auth.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import com.buyology.ecommerce.auth.dto.AppleOAuthRequest;
import com.buyology.ecommerce.auth.dto.FacebookOAuthRequest;
import com.buyology.ecommerce.auth.dto.ForgotPasswordRequest;
import com.buyology.ecommerce.auth.dto.GoogleOAuthRequest;
import com.buyology.ecommerce.auth.dto.OtpVerifyRequest;
import com.buyology.ecommerce.auth.dto.ResetPasswordRequest;
import com.buyology.ecommerce.auth.dto.SignInRequest;
import com.buyology.ecommerce.auth.dto.SignInResponse;
import com.buyology.ecommerce.auth.dto.SignUpRequest;
import com.buyology.ecommerce.auth.dto.SnapchatOAuthRequest;
import com.buyology.ecommerce.auth.service.AppleOAuthService;
import com.buyology.ecommerce.auth.service.AuthService;
import com.buyology.ecommerce.auth.service.FacebookOAuthService;
import com.buyology.ecommerce.auth.service.GoogleOAuthService;
import com.buyology.ecommerce.auth.service.SnapchatOAuthService;
import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.service.TokenService.RotateTokensResult;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.notification.service.PushTokenService;
import com.buyology.ecommerce.user.domain.Users;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/auth")
@Tag(name = "Authentication", description = "Authentication APIs for users")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    private final AuthService authService;
    private final GoogleOAuthService googleOAuthService;
    private final AppleOAuthService appleOAuthService;
    private final FacebookOAuthService facebookOAuthService;
    private final SnapchatOAuthService snapchatOAuthService;
    private final TokenService tokenService;
    private final PushTokenService pushTokenService;

    public AuthController(AuthService authService,
            GoogleOAuthService googleOAuthService,
            AppleOAuthService appleOAuthService,
            FacebookOAuthService facebookOAuthService,
            SnapchatOAuthService snapchatOAuthService,
            TokenService tokenService,
            PushTokenService pushTokenService) {
        this.authService = authService;
        this.googleOAuthService = googleOAuthService;
        this.appleOAuthService = appleOAuthService;
        this.facebookOAuthService = facebookOAuthService;
        this.snapchatOAuthService = snapchatOAuthService;
        this.tokenService = tokenService;
        this.pushTokenService = pushTokenService;
    }

    // ── Registration ──────────────────────────────────────────────────────────

    @Operation(summary = "Initiate registration",
            description = "Validates credentials and sends an OTP to the user's email")
    @PostMapping("/signup")
    public ResponseEntity<ApiResponse<String>> signup(@Valid @RequestBody SignUpRequest request) {
        return authService.signup(request);
    }

    @Operation(summary = "Verify OTP",
            description = "Verifies the OTP and completes registration. " +
                    "Access token is returned in the JSON body. " +
                    "Refresh token is delivered as an HttpOnly Set-Cookie header " +
                    "(Path=/auth/refresh, MaxAge=7d). " +
                    "NOTE: Swagger UI cannot display HttpOnly cookies — use curl or Postman to inspect.")
    @PostMapping("/verify-otp")
    public ResponseEntity<ApiResponse<SignInResponse>> verifyOtp(
            @RequestBody OtpVerifyRequest request,
            HttpServletRequest httpRequest) {
        return authService.verifyOtp(request, httpRequest);
    }

    // ── Signin ────────────────────────────────────────────────────────────────

    @Operation(summary = "Sign in",
            description = "Authenticate with email and password. " +
                    "Access token is returned in the JSON body. " +
                    "Refresh token is delivered as an HttpOnly Set-Cookie header " +
                    "(Path=/auth/refresh, MaxAge=7d). " +
                    "NOTE: Swagger UI cannot display HttpOnly cookies — use curl or Postman to inspect.")
    @PostMapping("/signin")
    public ResponseEntity<ApiResponse<SignInResponse>> signin(
            @RequestBody SignInRequest request,
            HttpServletRequest httpRequest) {
        return authService.signin(request, httpRequest);
    }

    // ── Forgot / Reset password ───────────────────────────────────────────────

    @Operation(summary = "Forgot password",
            description = "Sends a 6-digit OTP to the registered email. " +
                    "Always returns 200 OK regardless of whether the email is registered " +
                    "(prevents user-enumeration). OTP expires in 10 minutes, max 5 attempts.")
    @PostMapping("/forgot-password")
    public ResponseEntity<ApiResponse<String>> forgotPassword(
            @RequestBody ForgotPasswordRequest request) {
        return authService.forgotPassword(request);
    }

    @Operation(summary = "Reset password",
            description = "Verifies the OTP sent to the email and updates the password. " +
                    "All active refresh tokens are revoked on success (forces re-login on every device).")
    @PostMapping("/reset-password")
    public ResponseEntity<ApiResponse<String>> resetPassword(
            @RequestBody ResetPasswordRequest request) {
        return authService.resetPassword(request);
    }

    // ── Token refresh ─────────────────────────────────────────────────────────

    @Operation(summary = "Refresh access token",
            description = "Reads the refresh_token HttpOnly cookie (Path=/auth/refresh), validates it, " +
                    "rotates it (old token revoked), and returns a new access token in JSON. " +
                    "A new HttpOnly cookie with the rotated refresh token is also set.")
    @PostMapping("/refresh")
    public ResponseEntity<ApiResponse<SignInResponse>> refresh(
            @CookieValue(name = TokenService.REFRESH_TOKEN_COOKIE, required = false) String sharedRefreshToken,
            @CookieValue(name = TokenService.DASHBOARD_REFRESH_TOKEN_COOKIE, required = false)
                    String dashboardRefreshToken,
            @CookieValue(name = TokenService.DISTRIBUTOR_REFRESH_TOKEN_COOKIE, required = false)
                    String distributorRefreshToken,
            HttpServletRequest httpRequest) {

        String audience = resolveAudience(httpRequest);
        String origin = httpRequest.getHeader(HttpHeaders.ORIGIN);

        // The refresh cookies travel to every site on the CORS list, so a page that is not a dashboard
        // host may not ask for a dashboard session. Refused before any token is read or rotated.
        if ("dashboard".equals(audience) && !tokenService.isDashboardOrigin(origin)) {
            return ApiResponse.failure(HttpStatus.FORBIDDEN, "Dashboard sessions are only available from the dashboard");
        }
        if ("distributor".equals(audience) && !tokenService.isDistributorOrigin(origin)) {
            return ApiResponse.failure(HttpStatus.FORBIDDEN, "Distributor sessions are only available from the distributor dashboard");
        }

        // Prefer the slot that belongs to this client. Only the dashboard falls back to the shared one,
        // which migrates a dashboard session issued before the split: it presents the old shared cookie
        // once, and the rotation below writes the replacement into the dashboard's own slot. Any other
        // client never touches the dashboard's cookie, because that is how a storefront script reached
        // a staff session.
        // The distributor dashboard reads its own slot only: it has no sessions from before the split.
        String refreshToken = "distributor".equals(audience)
                ? firstPresent(distributorRefreshToken, null)
                : "dashboard".equals(audience)
                ? firstPresent(dashboardRefreshToken, sharedRefreshToken)
                : firstPresent(sharedRefreshToken, null);

        if (refreshToken == null) {
            return ApiResponse.failure(HttpStatus.UNAUTHORIZED, "No refresh token provided");
        }

        try {
            String deviceInfo = httpRequest.getHeader("User-Agent");
            RotateTokensResult result = tokenService.rotateTokens(refreshToken, deviceInfo, audience, origin);

            return ResponseEntity.ok()
                    .header(HttpHeaders.SET_COOKIE, result.refreshCookieHeader())
                    .body(new ApiResponse<>(200, "Token refreshed successfully", result.signInResponse()));

        } catch (TokenService.DashboardOriginRefusedException e) {
            return ApiResponse.failure(HttpStatus.FORBIDDEN, e.getMessage());
        } catch (SecurityException e) {
            return ApiResponse.failure(HttpStatus.UNAUTHORIZED, e.getMessage());
        } catch (Exception e) {
            log.error("Token refresh failed: {}", e.getMessage(), e);
            return ApiResponse.failure(HttpStatus.UNAUTHORIZED, "Invalid or expired refresh token");
        }
    }

    // ── Logout ────────────────────────────────────────────────────────────────

    /**
     * Ends the session and clears the cookie. Clients should call {@code /auth/refresh/logout}.
     *
     * <p>The refresh cookie has {@code Path=/auth/refresh}, so a browser or an app's cookie jar sends it
     * under that path and nowhere else. {@code /auth/logout} therefore never saw it: it revoked nothing
     * and only cleared the client's copy, leaving a copied token good until it expired. It stays because
     * installed apps still call it, and its Set-Cookie is still what clears their cookie. Widening the
     * cookie path instead is not an option: browsers would keep the old cookie and send it first.
     */
    @Operation(summary = "Logout",
            description = "POST /auth/refresh/logout revokes the session in the database and clears the "
                    + "HttpOnly cookie. POST /auth/logout is kept for older clients: the cookie's path keeps "
                    + "it from reaching that address, so it only clears the cookie.")
    @PostMapping({"/logout", "/refresh/logout"})
    public ResponseEntity<ApiResponse<String>> logout(
            @CookieValue(name = TokenService.REFRESH_TOKEN_COOKIE, required = false) String sharedRefreshToken,
            @CookieValue(name = TokenService.DASHBOARD_REFRESH_TOKEN_COOKIE, required = false)
                    String dashboardRefreshToken,
            @CookieValue(name = TokenService.DISTRIBUTOR_REFRESH_TOKEN_COOKIE, required = false)
                    String distributorRefreshToken,
            HttpServletRequest httpRequest) {

        String audience = resolveAudience(httpRequest);

        // X-Client-Type is only a claim. A page that is not the dashboard does not speak for it.
        if ("dashboard".equals(audience)
                && !tokenService.isDashboardOrigin(httpRequest.getHeader(HttpHeaders.ORIGIN))) {
            return ApiResponse.failure(HttpStatus.FORBIDDEN, "Dashboard sessions are only available from the dashboard");
        }
        if ("distributor".equals(audience)
                && !tokenService.isDistributorOrigin(httpRequest.getHeader(HttpHeaders.ORIGIN))) {
            return ApiResponse.failure(HttpStatus.FORBIDDEN, "Distributor sessions are only available from the distributor dashboard");
        }

        // Sign out only the client that asked. Revoking every slot would make a storefront sign-out
        // end the admin's dashboard session in another tab, which is exactly what the split cookie
        // was introduced to stop. That is also why, unlike a refresh, only the dashboard falls back
        // to another slot: its session may still sit in the shared one, and no other client's does.
        String refreshToken = "distributor".equals(audience)
                ? firstPresent(distributorRefreshToken, null)
                : "dashboard".equals(audience)
                ? firstPresent(dashboardRefreshToken, sharedRefreshToken)
                : firstPresent(sharedRefreshToken, null);

        if (refreshToken != null) {
            // Read first: whose session this is, for what it left on the device.
            var session = sessionOwner(refreshToken);
            tokenService.revokeRefreshToken(refreshToken);
            session.ifPresent(owner -> forgetDevice(owner, audience));
        }

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, tokenService.buildClearRefreshTokenCookieString(audience))
                .body(new ApiResponse<>(200, "Logged out successfully", null));
    }

    /** Whose session the cookie belongs to, or empty when it cannot be read. Never fails the sign-out. */
    private java.util.Optional<TokenService.SessionOwner> sessionOwner(String refreshToken) {
        try {
            return tokenService.sessionOf(refreshToken);
        } catch (RuntimeException e) {
            log.warn("Could not read the session being signed out: {}", e.getMessage());
            return java.util.Optional.empty();
        }
    }

    /**
     * Stops the signed-out account's pushes on this device. Done here, with the refresh cookie, because the
     * app's own DELETE of its push token carries the access token, which is refused once that has expired,
     * and the phone then kept receiving the account's notifications. Never fails the sign-out.
     */
    private void forgetDevice(TokenService.SessionOwner session, String audience) {
        try {
            String client = session.clientType() != null ? session.clientType() : audience;
            pushTokenService.forgetSession(session.userId(), session.sessionId(), "mobile".equals(client),
                    session.live());
        } catch (RuntimeException e) {
            log.warn("Push token clean-up after sign-out failed: {}", e.getMessage());
        }
    }

    /** The client this request speaks for, defaulting to the storefront when it does not say. */
    private static String resolveAudience(HttpServletRequest request) {
        String header = request == null ? null : request.getHeader("X-Client-Type");
        if (header == null || header.isBlank()) {
            return "web";
        }
        return switch (header.trim().toLowerCase()) {
            case "dashboard", "distributor", "web", "mobile" -> header.trim().toLowerCase();
            default -> "web";
        };
    }

    /** The first of these cookie values that actually carries something, or null. */
    private static String firstPresent(String preferred, String fallback) {
        if (preferred != null && !preferred.isBlank()) {
            return preferred;
        }
        if (fallback != null && !fallback.isBlank()) {
            return fallback;
        }
        return null;
    }

    // ── Google OAuth ──────────────────────────────────────────────────────────

    @Operation(summary = "Google OAuth login",
            description = "Handles Google OAuth2 callback. Web flow: pass {code, redirectUri?}. " +
                          "Native (mobile) flow: pass {idToken}. Returns access and refresh tokens.")
    @PostMapping("/google/callback")
    public ResponseEntity<ApiResponse<SignInResponse>> googleCallback(
            @RequestBody GoogleOAuthRequest request,
            HttpServletRequest httpRequest) {
        try {
            AuthCredentials creds;
            if (request.getIdToken() != null && !request.getIdToken().isBlank()) {
                creds = googleOAuthService.processGoogleNativeIdToken(request.getIdToken());
            } else if (request.getCode() != null && !request.getCode().isBlank()) {
                creds = googleOAuthService.processGoogleOAuth(request.getCode(), request.getRedirectUri());
            } else {
                return ApiResponse.failure(HttpStatus.BAD_REQUEST, "code or idToken is required");
            }
            return authService.buildSigninResponse(creds, httpRequest);
        } catch (IllegalArgumentException e) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (Exception e) {
            log.error("Google OAuth callback failed: {}", e.getMessage(), e);
            return ApiResponse.failure(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong during login");
        }
    }

    // ── Facebook OAuth ────────────────────────────────────────────────────────

    @Operation(summary = "Facebook OAuth login",
            description = "Handles Facebook Login. Web flow: pass {code, redirectUri?}. " +
                          "Native (mobile SDK) flow: pass {accessToken}.")
    @PostMapping("/facebook/callback")
    public ResponseEntity<ApiResponse<SignInResponse>> facebookCallback(
            @RequestBody FacebookOAuthRequest request,
            HttpServletRequest httpRequest) {
        boolean hasCode = request.getCode() != null && !request.getCode().isBlank();
        boolean hasToken = request.getAccessToken() != null && !request.getAccessToken().isBlank();
        if (!hasCode && !hasToken) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "code or accessToken is required");
        }
        try {
            AuthCredentials creds = facebookOAuthService.processFacebookOAuth(request);
            return authService.buildSigninResponse(creds, httpRequest);
        } catch (IllegalArgumentException e) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (Exception e) {
            log.error("Facebook OAuth callback failed: {}", e.getMessage(), e);
            return ApiResponse.failure(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong during login");
        }
    }

    // ── Snapchat OAuth ────────────────────────────────────────────────────────

    @Operation(summary = "Snapchat OAuth login",
            description = "Handles Snapchat Login Kit (PKCE). Pass {code, codeVerifier, redirectUri?}.")
    @PostMapping("/snapchat/callback")
    public ResponseEntity<ApiResponse<SignInResponse>> snapchatCallback(
            @RequestBody SnapchatOAuthRequest request,
            HttpServletRequest httpRequest) {
        try {
            AuthCredentials creds = snapchatOAuthService.processSnapchatOAuth(request);
            return authService.buildSigninResponse(creds, httpRequest);
        } catch (IllegalArgumentException e) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (Exception e) {
            log.error("Snapchat OAuth callback failed: {}", e.getMessage(), e);
            return ApiResponse.failure(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong during login");
        }
    }

    // ── Apple OAuth ───────────────────────────────────────────────────────────

    @PostMapping("/apple/challenge")
    public ResponseEntity<ApiResponse<java.util.Map<String, String>>> appleChallenge(
            @RequestBody java.util.Map<String, String> request) {
        try {
            return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .body(new ApiResponse<>(200, "Apple login challenge", java.util.Map.of(
                            "nonce", appleOAuthService.createChallenge(request.get("platform")))));
        } catch (IllegalArgumentException e) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @Operation(summary = "Apple OAuth login",
            description = "Handles Apple OAuth2 callback. Returns access and refresh tokens.")
    @PostMapping("/apple/callback")
    public ResponseEntity<ApiResponse<SignInResponse>> appleCallback(
            @RequestBody AppleOAuthRequest request,
            HttpServletRequest httpRequest) {
        try {
            AuthCredentials creds = appleOAuthService.processAppleOAuth(request);
            return authService.buildSigninResponse(creds, httpRequest);
        } catch (IllegalArgumentException e) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (Exception e) {
            log.error("Apple OAuth callback failed: {}", e.getMessage(), e);
            return ApiResponse.failure(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong during login");
        }
    }
}
