package com.buyology.ecommerce.auth.service;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import javax.crypto.SecretKey;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.RefreshToken;
import com.buyology.ecommerce.auth.domain.RefreshToken.RevokeReason;
import com.buyology.ecommerce.auth.dto.SignInResponse;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRevocation;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.role.domain.UserPermission;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserPermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

import java.nio.charset.StandardCharsets;

@Service
public class TokenService {

    private static final Logger log = LoggerFactory.getLogger(TokenService.class);

    public static final String REFRESH_TOKEN_COOKIE = "refresh_token";

    /**
     * The dashboard's own refresh-token cookie.
     *
     * <p>A cookie is a single slot per name per host, and the dashboard, the supplier portal, the
     * storefront and the mobile web view all talk to the SAME api host. While they shared the name
     * {@code refresh_token} they shared one session: an admin who signed in to the storefront in the
     * same browser OVERWROTE their own dashboard cookie, and a storefront sign-out revoked the token
     * and cleared the cookie — ending the dashboard session from another tab, with no action in the
     * dashboard at all. That is invisible from inside the dashboard and looks exactly like "it logs
     * me out by itself".
     *
     * <p>Only the dashboard is given a separate name. The storefront and mobile keep
     * {@code refresh_token} so sessions already in the field are untouched by this change; a
     * dashboard session holding the old name is migrated on its next rotation, because
     * {@code AuthController} reads both and writes the one that belongs to the caller.
     */
    public static final String DASHBOARD_REFRESH_TOKEN_COOKIE = "refresh_token_dashboard";

    /**
     * The distributor dashboard's refresh token, in a slot of its own: a distributor session and a staff
     * dashboard session in the same browser never overwrite or rotate each other.
     */
    public static final String DISTRIBUTOR_REFRESH_TOKEN_COOKIE = "refresh_token_distributor";

    /** Ties a signup code to the client that asked for it. See {@code AuthService.signup}. */
    public static final String SIGNUP_NONCE_COOKIE = "signup_nonce";

    /** Access-token claim holding the login's {@code token_version}. */
    private static final String TOKEN_VERSION_CLAIM = "tv";

    /**
     * Access-token claim naming the sign-in session (the refresh-token family) the token was minted for.
     * What a device registers with the token, its push token, is tied to that session, so signing out
     * of it can remove the registration without a working access token. See {@link #getSessionId}.
     */
    private static final String SESSION_CLAIM = "sid";

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final RefreshTokenRepository refreshTokenRepository;
    private final UserRoleRepository userRoleRepository;
    private final RolePermissionRepository rolePermissionRepository;
    private final UserPermissionRepository userPermissionRepository;
    private final SecretKey signingKey;
    private final String issuer;
    private final long accessTokenValidityMinutes;
    private final long refreshTokenValidityDays;
    private final boolean cookieSecure;
    /** How long after a rotation the superseded token is still accepted. See rotateTokens. */
    private final long refreshReuseGraceSeconds;

    /**
     * How long one sign-in can last, however often it refreshes. Each rotation grants a fresh token
     * lifetime, so without this a stolen cookie that keeps refreshing never ends. 0 = no limit.
     */
    @Value("${jwt.refresh-session-max-age-days:365}")
    private long refreshSessionMaxAgeDays = 365;

    /** Where a dashboard session may be used from, comma-separated. See {@link #isDashboardOrigin}. */
    @Value("${app.dashboard.allowed-origins:}")
    private String dashboardAllowedOrigins = "";

    /** The dashboard's own address, whose origin joins {@link #DEFAULT_DASHBOARD_ORIGINS} when no list is set. */
    @Value("${app.dashboard-base-url:}")
    private String dashboardBaseUrl = "";

    /** Where a distributor session may be used from, comma-separated. See {@link #isDistributorOrigin}. */
    @Value("${app.distributor.allowed-origins:}")
    private String distributorAllowedOrigins = "";

    /** The distributor dashboard's own address, whose origin joins {@link #DEFAULT_DISTRIBUTOR_ORIGINS}. */
    @Value("${distributor.dashboard-base-url:}")
    private String distributorBaseUrl = "";

    /**
     * How long one dashboard sign-in can last, however often it refreshes, in hours. The dashboard renews
     * on a timer while a tab is open, so without this an open tab stayed signed in for good. 0 = no limit.
     */
    @Value("${jwt.dashboard-session-max-age-hours:12}")
    private long dashboardSessionMaxAgeHours = 12;

    /**
     * The dashboard hosts, used when {@code app.dashboard.allowed-origins} is blank. Staff sign in only
     * here, so a blank setting fails closed to these instead of to "anything on the CORS list".
     */
    public static final List<String> DEFAULT_DASHBOARD_ORIGINS = List.of(
            "https://dashboard.buyology.online",
            "https://admin.buyology.online",
            "https://supplier.buyology.online",
            "https://dashboard.dithari.com");

    /** The distributor dashboard host, used when {@code app.distributor.allowed-origins} is blank. */
    public static final List<String> DEFAULT_DISTRIBUTOR_ORIGINS = List.of("https://distributor.dithari.com");

    /**
     * A dashboard session used, or asked for, from a page that is not a dashboard host. The controller
     * answers 403 for it rather than 401, so it reads as "not from here" and not as "signed out".
     */
    public static class DashboardOriginRefusedException extends SecurityException {
        public DashboardOriginRefusedException() {
            super("Dashboard sessions are only available from the dashboard");
        }
    }

    public TokenService(
            RefreshTokenRepository refreshTokenRepository,
            UserRoleRepository userRoleRepository,
            RolePermissionRepository rolePermissionRepository,
            UserPermissionRepository userPermissionRepository,
            @Value("${jwt.secret}") String secret,
            @Value("${jwt.issuer:buyology-ecommerce-service}") String issuer,
            @Value("${jwt.access-token-validity-minutes}") long accessTokenValidityMinutes,
            @Value("${jwt.refresh-token-validity-days}") long refreshTokenValidityDays,
            @Value("${cookie.secure:true}") boolean cookieSecure,
            @Value("${jwt.refresh-reuse-grace-seconds:30}") long refreshReuseGraceSeconds) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.userRoleRepository = userRoleRepository;
        this.rolePermissionRepository = rolePermissionRepository;
        this.userPermissionRepository = userPermissionRepository;
        // HS256 signing key. JwtSecretValidator guarantees the secret is >= 32 chars
        // (>= 256 bits), which Keys.hmacShaKeyFor requires.
        this.signingKey = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.issuer = issuer;
        this.accessTokenValidityMinutes = accessTokenValidityMinutes;
        this.refreshTokenValidityDays = refreshTokenValidityDays;
        this.cookieSecure = cookieSecure;
        this.refreshReuseGraceSeconds = refreshReuseGraceSeconds;
    }

    // ---------------------------
    // Expiry helpers
    // ---------------------------

    public long getAccessTokenExpirySeconds() {
        return accessTokenValidityMinutes * 60;
    }

    // ---------------------------
    // Generate access token (JWT — HS256, signed with jjwt)
    // ---------------------------
    public String generateAccessToken(AuthCredentials authCredentials) {
        return generateAccessToken(authCredentials, "web");
    }

    public String generateAccessToken(AuthCredentials authCredentials, String audience) {
        return generateAccessToken(authCredentials, audience, null);
    }

    /** As above, for the sign-in session {@code sessionId} (its refresh-token family); null names none. */
    public String generateAccessToken(AuthCredentials authCredentials, String audience, UUID sessionId) {
        String safeAudience = (audience == null || audience.isBlank()) ? "web" : audience;

        Instant now = Instant.now();
        Instant exp = now.plus(accessTokenValidityMinutes, ChronoUnit.MINUTES);

        UUID userId = authCredentials.getUserId();

        // Fetch assigned role names and IDs
        List<String> roleNames = userRoleRepository.findRoleNamesByUserId(userId);
        List<UUID> roleIds = userRoleRepository.findRoleIdsByUserId(userId);

        // Start with permissions granted by the assigned roles
        Set<String> effectivePermissions = new HashSet<>();
        if (!roleIds.isEmpty()) {
            effectivePermissions.addAll(rolePermissionRepository.findPermissionCodesByRoleIds(roleIds));
        }

        // Apply direct ALLOW / DENY overrides
        List<UserPermission> overrides = userPermissionRepository.findWithPermissionByUserId(userId);
        for (UserPermission override : overrides) {
            if (override.getEffect() == UserPermission.Effect.ALLOW) {
                effectivePermissions.add(override.getPermission().getCode());
            } else if (override.getEffect() == UserPermission.Effect.DENY) {
                effectivePermissions.remove(override.getPermission().getCode());
            }
        }

        return Jwts.builder()
                .issuer(issuer)
                .audience().add(safeAudience).and()
                .subject(authCredentials.getId().toString())
                .claim("uid", userId.toString())
                .claim("roles", List.copyOf(roleNames))
                .claim("customRoles", userRoleRepository.findCustomRoleNamesByUserId(userId))
                .claim("permissions", List.copyOf(effectivePermissions))
                .claim(TOKEN_VERSION_CLAIM, authCredentials.getTokenVersion())
                // A null value leaves the claim out.
                .claim(SESSION_CLAIM, sessionId == null ? null : sessionId.toString())
                .issuedAt(Date.from(now))
                .expiration(Date.from(exp))
                .signWith(signingKey)
                .compact();
    }

    // ---------------------------
    // Validate / parse access token (jjwt — verifies signature, expiry, issuer)
    // ---------------------------
    public boolean validateAccessToken(String token) {
        return parseClaims(token) != null;
    }

    /**
     * Returns the authenticated subject (the AuthCredentials id) from a valid token, or null.
     */
    public UUID getAuthCredentialId(String token) {
        Claims claims = parseClaims(token);
        if (claims == null) return null;
        try {
            return UUID.fromString(claims.getSubject());
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Returns the audience claim from a valid token, or "web" when absent/invalid.
     */
    public String getAudience(String token) {
        Claims claims = parseClaims(token);
        if (claims == null) return "web";
        Set<String> aud = claims.getAudience();
        if (aud == null || aud.isEmpty()) return "web";
        return aud.iterator().next();
    }

    /**
     * The login version this token was issued under, which stops matching once the password is reset.
     *
     * <p>A token from before versions existed has none and reads as 0, the version of every login that
     * has never been reset, which is what lets this roll out without signing anybody out.
     */
    public int getTokenVersion(String token) {
        Claims claims = parseClaims(token);
        if (claims == null) return -1;
        Integer version = claims.get(TOKEN_VERSION_CLAIM, Integer.class);
        return version == null ? 0 : version;
    }

    /**
     * The sign-in session a valid access token was minted for, or null: for an invalid token, and for one
     * issued before tokens named their session (those age out within the access-token lifetime).
     */
    public UUID getSessionId(String token) {
        Claims claims = parseClaims(token);
        Object sessionId = claims == null ? null : claims.get(SESSION_CLAIM);
        if (sessionId == null) {
            return null;
        }
        try {
            return UUID.fromString(sessionId.toString());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Parses and fully validates the token (signature, expiry, issuer). Returns the
     * claims on success, or null on any validation failure. Never logs token material.
     */
    private Claims parseClaims(String token) {
        try {
            Jws<Claims> jws = Jwts.parser()
                    .verifyWith(signingKey)
                    .requireIssuer(issuer)
                    .build()
                    .parseSignedClaims(token);
            return jws.getPayload();
        } catch (Exception e) {
            log.warn("[JWT] Access token validation failed: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    // ---------------------------
    // Persist refresh token (opaque, random, stored hashed)
    // ---------------------------

    /**
     * Holds a freshly issued refresh token: the persisted entity (with the HASH stored)
     * and the RAW value that must be handed to the client (and never persisted).
     */
    public record IssuedRefreshToken(RefreshToken token, String rawValue) {}

    public IssuedRefreshToken generateRefreshToken(AuthCredentials authCredentials, String deviceInfo) {
        return generateRefreshToken(authCredentials, deviceInfo, null);
    }

    /**
     * Issues a refresh token that remembers which client it was issued to.
     *
     * <p>The audience is stamped on the row so {@link #rotateTokens} can re-mint access tokens for
     * the SAME client without asking the request again — see the note there.
     */
    public IssuedRefreshToken generateRefreshToken(AuthCredentials authCredentials, String deviceInfo,
                                                   String audience) {
        return issueRefreshToken(authCredentials, deviceInfo, audience, UUID.randomUUID(), Instant.now(),
                authCredentials.getTokenVersion());
    }

    /** One token of a session: a sign-in starts the session, and rotation carries it forward. */
    private IssuedRefreshToken issueRefreshToken(AuthCredentials authCredentials, String deviceInfo,
                                                 String audience, UUID familyId, Instant sessionStartedAt,
                                                 int credentialVersion) {
        String rawValue = newOpaqueToken();
        String hashed = SecurityUtils.sha256Hex(rawValue);
        Instant expiry = Instant.now().plus(refreshTokenValidityDays, ChronoUnit.DAYS);
        Instant sessionEnds = sessionEndsAt(sessionStartedAt, normalizeAudience(audience));
        if (sessionEnds != null && sessionEnds.isBefore(expiry)) {
            expiry = sessionEnds;
        }
        RefreshToken token = new RefreshToken(authCredentials, hashed, expiry, deviceInfo);
        token.setClientType(normalizeAudience(audience));
        token.setFamilyId(familyId);
        token.setSessionStartedAt(sessionStartedAt);
        token.setTokenVersion(credentialVersion);
        RefreshToken saved = refreshTokenRepository.save(token);
        return new IssuedRefreshToken(saved, rawValue);
    }

    /**
     * When a session that started at {@code sessionStartedAt} must end, however often it refreshes, or
     * null for never. A dashboard session has the shorter of the two ceilings.
     */
    Instant sessionEndsAt(Instant sessionStartedAt, String audience) {
        if (sessionStartedAt == null) {
            return null;
        }
        Instant ends = refreshSessionMaxAgeDays > 0
                ? sessionStartedAt.plus(refreshSessionMaxAgeDays, ChronoUnit.DAYS)
                : null;
        if (("dashboard".equals(audience) || "distributor".equals(audience)) && dashboardSessionMaxAgeHours > 0) {
            Instant dashboardEnds = sessionStartedAt.plus(dashboardSessionMaxAgeHours, ChronoUnit.HOURS);
            if (ends == null || dashboardEnds.isBefore(ends)) {
                ends = dashboardEnds;
            }
        }
        return ends;
    }

    /**
     * The canonical spelling of a client type, or null when there isn't one.
     *
     * <p>Null is meaningful and is NOT collapsed to "web": it records that the session never said
     * which client it belongs to, which is what lets rotation tell "this is a storefront session"
     * apart from "nobody ever said", and treat only the second as open to the header.
     */
    private static String normalizeAudience(String audience) {
        if (audience == null || audience.isBlank()) {
            return null;
        }
        String normalized = audience.trim().toLowerCase();
        return switch (normalized) {
            case "dashboard", "distributor", "web", "mobile" -> normalized;
            default -> null;
        };
    }

    private static String newOpaqueToken() {
        byte[] bytes = new byte[32]; // 256 bits of entropy
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    // ---------------------------
    // Cookie string builders
    // These return the full Set-Cookie header value as a String.
    // The caller includes it in a ResponseEntity via .header(HttpHeaders.SET_COOKIE, ...).
    // ---------------------------

    /**
     * The cookie name a given client's refresh token belongs in.
     *
     * <p>See {@link #DASHBOARD_REFRESH_TOKEN_COOKIE} for why the dashboard needs its own slot.
     */
    public static String refreshCookieNameFor(String audience) {
        String normalized = audience == null ? "" : audience.trim();
        if ("dashboard".equalsIgnoreCase(normalized)) return DASHBOARD_REFRESH_TOKEN_COOKIE;
        if ("distributor".equalsIgnoreCase(normalized)) return DISTRIBUTOR_REFRESH_TOKEN_COOKIE;
        return REFRESH_TOKEN_COOKIE;
    }

    /**
     * Returns the Set-Cookie header value for a new refresh token.
     * HttpOnly=true, Path=/auth/refresh, MaxAge=jwt.refresh-token-validity-days.
     * Secure flag is driven by the cookie.secure property (false in dev, true in prod).
     */
    public String buildRefreshTokenCookieString(String tokenValue) {
        return buildRefreshTokenCookieString(tokenValue, null);
    }

    /** As above, in the cookie slot belonging to {@code audience} — see {@link #refreshCookieNameFor}. */
    public String buildRefreshTokenCookieString(String tokenValue, String audience) {
        return ResponseCookie.from(refreshCookieNameFor(audience), tokenValue)
                .httpOnly(true)
                .secure(cookieSecure)
                // Frontends live on different subdomains (buyology.online / admin. /
                // supplier.) than the API (api.buyology.online), so the refresh cookie
                // must cross origins on a credentialed XHR. SameSite=None (Secure)
                // allows that in prod; Strict/Lax silently drop it for some browsers
                // (notably Safari) and after OAuth redirects. Dev is insecure, where
                // None is rejected, so fall back to Lax there.
                .sameSite(cookieSecure ? "None" : "Lax")
                .path("/auth/refresh")
                .maxAge(Duration.ofDays(refreshTokenValidityDays))
                .build()
                .toString();
    }

    /**
     * Returns a Set-Cookie header value that immediately expires the refresh token cookie.
     * Used by /auth/logout to force the browser to delete it.
     */
    public String buildClearRefreshTokenCookieString() {
        return buildClearRefreshTokenCookieString(null);
    }

    /**
     * Clears only the cookie belonging to {@code audience}.
     *
     * <p>Scoped deliberately: clearing every slot would make a storefront sign-out end the admin's
     * dashboard session, which is the behaviour the split cookie exists to stop.
     */
    public String buildClearRefreshTokenCookieString(String audience) {
        return ResponseCookie.from(refreshCookieNameFor(audience), "")
                .httpOnly(true)
                .secure(cookieSecure)
                // Frontends live on different subdomains (buyology.online / admin. /
                // supplier.) than the API (api.buyology.online), so the refresh cookie
                // must cross origins on a credentialed XHR. SameSite=None (Secure)
                // allows that in prod; Strict/Lax silently drop it for some browsers
                // (notably Safari) and after OAuth redirects. Dev is insecure, where
                // None is rejected, so fall back to Lax there.
                .sameSite(cookieSecure ? "None" : "Lax")
                .path("/auth/refresh")
                .maxAge(0)
                .build()
                .toString();
    }

    /**
     * Returns the Set-Cookie header value tying a signup to this client. It only needs to reach the
     * step that uses it, so that is the only path it is sent to, and it lasts as long as the code.
     */
    public String buildSignupNonceCookieString(String nonce, Duration lifetime) {
        return ResponseCookie.from(SIGNUP_NONCE_COOKIE, nonce)
                .httpOnly(true)
                .secure(cookieSecure)
                // Cross-origin from the storefront, as for the refresh cookie above.
                .sameSite(cookieSecure ? "None" : "Lax")
                .path("/auth/verify-otp")
                .maxAge(lifetime)
                .build()
                .toString();
    }

    // ---------------------------
    // Token rotation for /auth/refresh
    // ---------------------------

    /**
     * Result of a token rotation.
     * The controller puts the cookie string in the ResponseEntity via ResponseEntity.ok()
     * .header(HttpHeaders.SET_COOKIE, result.refreshCookieHeader()).body(...).
     */
    public record RotateTokensResult(SignInResponse signInResponse, String refreshCookieHeader) {}

    /**
     * Validates the incoming refresh token, revokes it (one-time use), issues a fresh pair,
     * and returns both the new access token response and the new cookie header string.
     *
     * @throws SecurityException when the token is invalid, expired, or already revoked
     */
    public RotateTokensResult rotateTokens(String refreshTokenValue, String deviceInfo) {
        return rotateTokens(refreshTokenValue, deviceInfo, "web");
    }

    public RotateTokensResult rotateTokens(String refreshTokenValue, String deviceInfo, String audience) {
        return rotateTokens(refreshTokenValue, deviceInfo, audience, null);
    }

    /** As above, for a request from {@code origin}, which is null when it did not come from a page. */
    public RotateTokensResult rotateTokens(String refreshTokenValue, String deviceInfo, String audience,
                                           String origin) {
        String hashed = SecurityUtils.sha256Hex(refreshTokenValue);
        RefreshToken existing = refreshTokenRepository.findByToken(hashed)
                .orElseThrow(() -> new SecurityException("Invalid refresh token"));

        if (existing.isExpired()) {
            throw new SecurityException("Refresh token expired or revoked");
        }

        // Which client this session belongs to is a property OF THE SESSION, not of the request
        // doing the refresh. Taking it from X-Client-Type on every call is what signed admins out
        // of the dashboard: the audience decides whether a privileged account is authenticated at
        // all (JwtAuthenticationFilter drops any admin/supplier principal whose token is not
        // audience "dashboard"), the header defaults to "web" when absent, and a page reload's
        // refresh that omitted it therefore re-minted a working admin token as one the filter
        // rejects. Every later request was anonymous, which the dashboard reads as a logout.
        //
        // The stored value wins, so rotation cannot change what the session is. The header is
        // consulted only for sessions issued before that value was recorded, which heal on the
        // next sign-in.
        String effectiveAudience = existing.getClientType() != null
                ? existing.getClientType()
                : audience;

        // The session's cookie travels to every site on the CORS allowlist, so a script running on the
        // storefront could otherwise mint an admin token for staff signed in to the same browser.
        // Refused before anything changes, so the attempt does not cost the real dashboard its session.
        if ("dashboard".equals(effectiveAudience) && !isDashboardOrigin(origin)) {
            throw new DashboardOriginRefusedException();
        }
        // The same rule for the distributor dashboard, against its own origins.
        if ("distributor".equals(effectiveAudience) && !isDistributorOrigin(origin)) {
            throw new DashboardOriginRefusedException();
        }

        UUID familyId = existing.getFamilyId() != null ? existing.getFamilyId() : UUID.randomUUID();
        Instant sessionStartedAt = existing.getSessionStartedAt() != null
                ? existing.getSessionStartedAt()
                : existing.getCreatedAt();

        // The absolute ceiling, checked here as well as in the stored expiry: a row written before the
        // dashboard limit existed still carries 30 days. The start time is carried over on every
        // rotation, so refreshing cannot push it back.
        Instant sessionEnds = sessionEndsAt(sessionStartedAt, normalizeAudience(effectiveAudience));
        if (sessionEnds != null && !sessionEnds.isAfter(Instant.now())) {
            throw new SecurityException("Session expired, please sign in again");
        }

        // Nothing is locked between this read and the writes below, so a reset can land anywhere in
        // them, and its bulk revoke cannot see the token this is about to write. That token keeps the
        // version read here, before the claim, which a reset has by then moved on from: it can never
        // rotate, and the access token minted beside it dies at the filter. So whichever way the two
        // interleave, the session ends. A token with no version is older than the column.
        AuthCredentials creds = existing.getAuthCredential();
        int credentialVersion = creds.getTokenVersion();
        if (existing.getTokenVersion() != null && existing.getTokenVersion() != credentialVersion) {
            throw new SecurityException("Refresh token expired or revoked");
        }

        if (existing.isRevoked()) {
            requireRotatedWithinGrace(existing.getRevokeReason(), existing.getUpdatedAt(), existing.getFamilyId());
        } else if (refreshTokenRepository.claimForRotation(existing, familyId, sessionStartedAt, Instant.now()) == 0) {
            // Revoked since the read: by a sibling refresh, which the grace is for, or on purpose.
            RefreshTokenRevocation revocation = refreshTokenRepository.findRevocation(existing)
                    .orElseThrow(() -> new SecurityException("Refresh token expired or revoked"));
            requireRotatedWithinGrace(revocation.reason(), revocation.revokedAt(), existing.getFamilyId());
        }

        String newAccessToken = generateAccessToken(creds, effectiveAudience, familyId);
        IssuedRefreshToken newRefreshToken = issueRefreshToken(creds, deviceInfo, effectiveAudience, familyId,
                sessionStartedAt, credentialVersion);

        // A sign-out's update cannot see a token that was not there yet, so this looks back once it is.
        // What it finds on the claimed token says the session ended meanwhile. See endSession.
        RevokeReason endedBy = refreshTokenRepository.findRevocation(existing)
                .map(RefreshTokenRevocation::reason)
                .orElse(null);
        if (!wasRotated(endedBy)) {
            endSession(familyId, endedBy);
            throw new SecurityException("Refresh token expired or revoked");
        }

        return new RotateTokensResult(
                new SignInResponse(newAccessToken, getAccessTokenExpirySeconds()),
                buildRefreshTokenCookieString(newRefreshToken.rawValue(), effectiveAudience)
        );
    }

    /** Lets an already revoked token through only as a sibling of the rotation that revoked it. */
    private void requireRotatedWithinGrace(RevokeReason reason, Instant revokedAt, UUID familyId) {
        // Only rotation earns the grace below. A token ended by a logout, a password reset or
        // staff was ended on purpose, and treating it as "just rotated" let anyone holding a copy
        // survive a reset by refreshing within the window.
        if (!wasRotated(reason)) {
            throw new SecurityException("Refresh token expired or revoked");
        }

        // A token presented after it was already rotated. Strictly single-use rotation treated
        // this as theft and threw, which logged people out constantly for an entirely innocent
        // reason: one page load fires several API calls at once, they all get a 401 on the same
        // expired access token, and they all then present the SAME refresh cookie. The first
        // rotation revokes it and the rest were rejected — so a simple refresh signed the user
        // out of both the storefront and the dashboard.
        //
        // Age separates the two cases. A browser's parallel requests arrive within milliseconds
        // of each other, so a token reused seconds after its rotation is the same client racing
        // itself. A token replayed minutes or days later is the case single-use rotation exists
        // to catch, and that still fails.
        //
        // updatedAt is the revocation time: revoke() stamps it, and nothing updates a token
        // after it is revoked.
        boolean withinGrace = revokedAt != null
                && revokedAt.isAfter(Instant.now().minusSeconds(refreshReuseGraceSeconds));
        if (!withinGrace) {
            // One of two clients holds a copy it should not, and nothing says which, so the whole
            // session ends and the real owner signs in again. A client that lost the response to
            // its own rotation was already signed out here: this token was all it had.
            if (familyId != null) {
                log.warn("[AUTH] Refresh token replayed outside the grace, ending session {}", familyId);
                endSession(familyId, RevokeReason.REPLAY);
            }
            throw new SecurityException("Refresh token expired or revoked");
        }
        // Back to the caller to issue a fresh pair. Deliberately NOT re-revoking: re-stamping
        // updatedAt on every reuse would slide the window forward indefinitely, so the grace
        // period is measured once from the original rotation and cannot be extended.
        log.debug("[AUTH] Refresh token reused {}ms after rotation — treating as a concurrent "
                        + "refresh rather than a replay",
                Duration.between(revokedAt, Instant.now()).toMillis());
    }

    private static boolean wasRotated(RevokeReason reason) {
        // Null is a token revoked by a replica from before reasons were recorded. Rotation is nearly
        // everything those rows are, and refusing them would sign out whoever refreshed during a deploy.
        return reason == null || reason == RevokeReason.ROTATED;
    }

    /**
     * Ends a session, including a rotation of it that is under way.
     *
     * <p>Two passes because that rotation's new token may not exist when the first one runs. The first
     * marks the token the rotation claimed. A rotation that looks back after that sees the mark and
     * ends its own token, and one that looked back before it had already written that token, which the
     * second pass then finds.
     */
    private void endSession(UUID familyId, RevokeReason reason) {
        Instant now = Instant.now();
        refreshTokenRepository.revokeFamily(familyId, reason, now);
        refreshTokenRepository.revokeFamily(familyId, reason, now);
    }

    /**
     * Whether a dashboard session may be used from this {@code Origin}.
     *
     * <p>With {@code app.dashboard.allowed-origins} set, that list is the whole answer. Left blank, it is
     * {@link #DEFAULT_DASHBOARD_ORIGINS} plus the origin of {@code app.dashboard-base-url}. It used to be
     * "every CORS origin except our customer sites", which still let any other site on the CORS list,
     * such as a business site or a Dithari store, mint a staff token in an admin's browser.
     *
     * <p>No Origin means no page sent the request, because a browser adds it to every POST and a script
     * cannot take it off, so there is nothing for this check to stop.
     */
    public boolean isDashboardOrigin(String origin) {
        if (origin == null || origin.isBlank()) {
            return true;
        }
        String candidate = normalizeOrigin(origin);
        if ("null".equals(candidate)) {
            return false;
        }
        return dashboardOrigins().contains(candidate);
    }

    /**
     * Whether a distributor session may be used from this {@code Origin}: {@code app.distributor.allowed-origins}
     * when set, else {@link #DEFAULT_DISTRIBUTOR_ORIGINS} plus the origin of {@code distributor.dashboard-base-url}.
     * Separate from the staff dashboard list, so the distributor site can never mint or refresh a staff
     * session and a staff dashboard never a distributor one. No Origin: not a page, nothing to stop.
     */
    public boolean isDistributorOrigin(String origin) {
        if (origin == null || origin.isBlank()) {
            return true;
        }
        String candidate = normalizeOrigin(origin);
        if ("null".equals(candidate)) {
            return false;
        }
        return distributorOrigins().contains(candidate);
    }

    /** The effective list {@link #isDistributorOrigin} checks against, normalised. */
    List<String> distributorOrigins() {
        List<String> configured = Arrays.stream((distributorAllowedOrigins == null ? "" : distributorAllowedOrigins).split(","))
                .map(TokenService::normalizeOrigin)
                .filter(allowed -> !allowed.isEmpty())
                .toList();
        if (!configured.isEmpty()) {
            return configured;
        }
        List<String> defaults = new java.util.ArrayList<>(DEFAULT_DISTRIBUTOR_ORIGINS);
        String base = originOf(distributorBaseUrl);
        if (base != null && !defaults.contains(base)) {
            defaults.add(base);
        }
        return List.copyOf(defaults);
    }

    /** The effective list {@link #isDashboardOrigin} checks against, normalised. */
    List<String> dashboardOrigins() {
        List<String> configured = Arrays.stream((dashboardAllowedOrigins == null ? "" : dashboardAllowedOrigins).split(","))
                .map(TokenService::normalizeOrigin)
                .filter(allowed -> !allowed.isEmpty())
                .toList();
        if (!configured.isEmpty()) {
            return configured;
        }
        List<String> defaults = new java.util.ArrayList<>(DEFAULT_DASHBOARD_ORIGINS);
        String base = originOf(dashboardBaseUrl);
        if (base != null && !defaults.contains(base)) {
            defaults.add(base);
        }
        return List.copyOf(defaults);
    }

    /** scheme://host[:port] of a URL, lower-cased, or null when it is not one. */
    private static String originOf(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            java.net.URI uri = java.net.URI.create(url.trim());
            if (uri.getScheme() == null || uri.getHost() == null) {
                return null;
            }
            String origin = uri.getScheme().toLowerCase() + "://" + uri.getHost().toLowerCase();
            return uri.getPort() == -1 ? origin : origin + ":" + uri.getPort();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String normalizeOrigin(String origin) {
        return origin.trim().replaceAll("/+$", "").toLowerCase();
    }

    // ---------------------------
    // Revoke refresh token (logout)
    // ---------------------------

    /**
     * Whose sign-in a refresh token belongs to: the user, the session (its family, null on a token older
     * than families), the client it was issued to (null when it never said), and whether the session was
     * still live (not expired, and not ended on purpose; a token that was merely rotated still counts).
     */
    public record SessionOwner(UUID userId, UUID sessionId, String clientType, boolean live) {}

    /**
     * Looks a refresh token up without changing it, so a sign-out can clean up what the session left on
     * the device. Empty when the value matches no token.
     */
    public Optional<SessionOwner> sessionOf(String refreshTokenValue) {
        if (refreshTokenValue == null || refreshTokenValue.isBlank()) {
            return Optional.empty();
        }
        return refreshTokenRepository.findByToken(SecurityUtils.sha256Hex(refreshTokenValue))
                .map(token -> new SessionOwner(
                        token.getAuthCredential().getUserId(),
                        token.getFamilyId(),
                        token.getClientType(),
                        !token.isExpired() && (!token.isRevoked() || wasRotated(token.getRevokeReason()))));
    }

    /** Ends the session this token belongs to, on this device. Other sign-ins are their own session. */
    public void revokeRefreshToken(String refreshTokenValue) {
        String hashed = SecurityUtils.sha256Hex(refreshTokenValue);
        refreshTokenRepository.findByToken(hashed).ifPresent(token -> {
            if (token.isRevoked() && !wasRotated(token.getRevokeReason())) {
                return;
            }
            if (token.getFamilyId() != null) {
                endSession(token.getFamilyId(), RevokeReason.LOGOUT);
            } else {
                token.revoke(RevokeReason.LOGOUT);
                refreshTokenRepository.save(token);
            }
        });
    }
}
