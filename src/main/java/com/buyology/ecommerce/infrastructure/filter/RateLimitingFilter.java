package com.buyology.ecommerce.infrastructure.filter;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.redis.lettuce.Bucket4jLettuce;
import io.github.bucket4j.redis.lettuce.cas.LettuceBasedProxyManager;
import io.lettuce.core.RedisClient;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import com.buyology.ecommerce.infrastructure.catalogue.CatalogueRefreshAuth;
import com.buyology.ecommerce.infrastructure.web.ClientIpResolver;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class RateLimitingFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(RateLimitingFilter.class);

    private final LettuceConnectionFactory connectionFactory;
    private final ObjectMapper objectMapper;

    // Which address a request is counted against, and how far forwarded headers are believed.
    // Untrusting by default, so a direct client cannot spoof its IP to mint fresh buckets.
    private final ClientIpResolver clientIpResolver;

    // Shared secret that lets the n8n product-integration workflow past throttling on the
    // product admin paths, and nowhere else. Blank = bypass disabled.
    private final String rateLimitBypassKey;

    // Lazily initialized; retries every 30 s if Redis is unavailable
    private volatile LettuceBasedProxyManager<String> proxyManager;
    private volatile long lastAttemptMs = 0;
    private static final long RETRY_INTERVAL_MS = 30_000;

    // Local in-memory fallback used for AUTH tiers when Redis is unavailable, so
    // brute-force protection survives a Redis outage (fail-closed-ish, not fail-open).
    // Per-instance only — acceptable degraded mode until Redis recovers.
    private final ConcurrentHashMap<String, Bucket> localBuckets = new ConcurrentHashMap<>();

    /** What the service key covers, each with everything below it. See {@link #bypassesThrottle}. */
    private static final List<String> PRODUCT_ADMIN_PATHS = List.of(
            "/api/admin/product",
            "/api/admin/product-imports",
            "/api/admin/specs",
            "/api/admin/spec-codes",
            "/api/admin/brand");

    /**
     * Per-minute ceiling for the ADMIN tier, overridable without a code deploy. The dashboard's real
     * appetite is only knowable in production — this is the lever to turn when admins report 429s,
     * rather than waiting on a release. 0 or less means "use the tier's built-in default".
     */
    private final int adminPerMinute;

    /**
     * Overrides for the two tiers that every visitor currently shares.
     *
     * <p>While {@code app.trust-forwarded-headers} is false, every tier except ADMIN is keyed on
     * the proxy's IP, so PUBLIC's 100/min and AUTH_REFRESH's 1200/min are budgets for the WHOLE
     * platform rather than per visitor. These exist so those ceilings can be raised from the
     * environment during an incident instead of waiting for a release. 0 or less means "use the
     * tier's built-in default".
     */
    private final int publicPerMinute;
    private final int authRefreshPerMinute;

    /** For tests: trusting forwarded headers from any peer, or not at all. */
    public RateLimitingFilter(LettuceConnectionFactory connectionFactory,
                              ObjectMapper objectMapper,
                              boolean trustForwardedHeaders,
                              String rateLimitBypassKey,
                              int adminPerMinute,
                              int publicPerMinute,
                              int authRefreshPerMinute) {
        this(connectionFactory, objectMapper, new ClientIpResolver(trustForwardedHeaders, "", ""),
                rateLimitBypassKey, adminPerMinute, publicPerMinute, authRefreshPerMinute);
    }

    @Autowired
    public RateLimitingFilter(LettuceConnectionFactory connectionFactory,
                              ObjectMapper objectMapper,
                              ClientIpResolver clientIpResolver,
                              @Value("${app.rate-limit.bypass-key:}") String rateLimitBypassKey,
                              @Value("${app.rate-limit.admin-per-minute:0}") int adminPerMinute,
                              @Value("${app.rate-limit.public-per-minute:0}") int publicPerMinute,
                              @Value("${app.rate-limit.auth-refresh-per-minute:0}") int authRefreshPerMinute) {
        this.connectionFactory = connectionFactory;
        this.objectMapper = objectMapper;
        this.clientIpResolver = clientIpResolver;
        this.rateLimitBypassKey = rateLimitBypassKey;
        this.adminPerMinute = adminPerMinute;
        this.publicPerMinute = publicPerMinute;
        this.authRefreshPerMinute = authRefreshPerMinute;
    }

    /**
     * Recognises this replica's own catalogue reloads, which are not visitors and must not spend the
     * shared PUBLIC budget. Optional, so tests and slices without the catalogue cache still build this.
     */
    private volatile CatalogueRefreshAuth catalogueRefreshAuth;

    @Autowired(required = false)
    public void setCatalogueRefreshAuth(CatalogueRefreshAuth catalogueRefreshAuth) {
        this.catalogueRefreshAuth = catalogueRefreshAuth;
    }

    /**
     * The bucket shape for a tier, applying an environment override where one is configured.
     * Anything without an override uses the tier's own constant, so a bad value can only affect the
     * tier it was set for — and the credential tiers (AUTH_SENSITIVE, AUTH_GENERAL) deliberately
     * have no override at all, so brute-force ceilings cannot be widened from the environment.
     */
    private BucketConfiguration configurationFor(RateLimitTier tier) {
        int override = switch (tier) {
            case ADMIN -> adminPerMinute;
            case PUBLIC -> publicPerMinute;
            case AUTH_REFRESH -> authRefreshPerMinute;
            default -> 0;
        };
        if (override > 0) {
            return perMinute(override);
        }
        return tier.buildConfiguration();
    }

    private static BucketConfiguration perMinute(int permits) {
        return BucketConfiguration.builder()
                .addLimit(Bandwidth.builder()
                        .capacity(permits)
                        .refillGreedy(permits, Duration.ofMinutes(1))
                        .build())
                .build();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String path = routingPath(request);

        if (isExcluded(path) || bypassesThrottle(request, path) || isCatalogueReload(request)) {
            filterChain.doFilter(request, response);
            return;
        }

        String clientIp = resolveClientIp(request);
        RateLimitTier tier = determineTier(path);
        BucketConfiguration configuration = configurationFor(tier);
        // The capacity is part of the key on purpose. Bucket4j stores a bucket's configuration
        // alongside its state and only calls the supplier when the key does not exist yet, so an
        // already-created bucket would keep its old capacity forever — and these keys have a TTL
        // measured in minutes, not the lifetime of the deployment. Without this, changing
        // app.rate-limit.admin-per-minute would look applied and do nothing.
        String bucketKey = "rl:" + tier.name() + ":" + capacityOf(configuration) + ":"
                + resolveBucketSubject(tier, clientIp);

        LettuceBasedProxyManager<String> pm = acquireProxyManager();
        if (pm == null) {
            // Redis is unavailable.
            // For auth-sensitive endpoints we must NOT fail open (that would disable
            // brute-force protection exactly when it matters most). Fall back to a
            // per-instance in-memory bucket so the limiter keeps working.
            if (tier.needsLocalFallback()) {
                applyLocalFallback(bucketKey, configuration, request, response, filterChain, path);
            } else {
                // Non-sensitive tiers: keep failing open to preserve availability.
                filterChain.doFilter(request, response);
            }
            return;
        }

        try {
            var bucket = pm.builder().build(bucketKey, () -> configuration);
            ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
            handleProbe(probe, request, response, filterChain, path);
        } catch (Exception e) {
            log.warn("Rate limiting error on {} (Redis path): {}", path, e.getMessage());
            // Redis errored mid-request. Protect auth-sensitive endpoints with the
            // local fallback instead of waving the request through.
            if (tier.needsLocalFallback()) {
                applyLocalFallback(bucketKey, configuration, request, response, filterChain, path);
            } else {
                filterChain.doFilter(request, response);
            }
        }
    }

    /**
     * The path Spring routes this request on, which is the one the tier has to be chosen from.
     *
     * <p>Not {@code getRequestURI()}: that is the raw URI, still percent-encoded, while the servlet path
     * has been decoded and normalised by the container. {@code /%61uth/signin} reaches the sign-in
     * handler but matched nothing in {@link #determineTier}, so encoding one letter moved a credential
     * call from 5 a minute into the public tier. The raw URI is only a fallback for a request with no
     * servlet mapping, which is a mock request in a test.
     */
    static String routingPath(HttpServletRequest request) {
        String servletPath = request.getServletPath();
        String pathInfo = request.getPathInfo();
        String path = (servletPath == null ? "" : servletPath) + (pathInfo == null ? "" : pathInfo);
        return path.isEmpty() ? request.getRequestURI() : path;
    }

    /**
     * Throttles using a per-instance in-memory bucket. Used for auth tiers when Redis
     * is unavailable so brute-force protection does not silently disappear.
     */
    private void applyLocalFallback(String bucketKey, BucketConfiguration configuration,
                                    HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain, String path)
            throws ServletException, IOException {
        Bucket localBucket = localBuckets.computeIfAbsent(bucketKey,
                k -> Bucket.builder().addLimit(configuration.getBandwidths()[0]).build());
        ConsumptionProbe probe = localBucket.tryConsumeAndReturnRemaining(1);
        handleProbe(probe, request, response, filterChain, path);
    }

    /**
     * Applies the outcome of a bucket consumption probe: forwards the request when a
     * token was consumed, otherwise writes a 429 with Retry-After.
     */
    private void handleProbe(ConsumptionProbe probe, HttpServletRequest request,
                             HttpServletResponse response, FilterChain filterChain, String path)
            throws ServletException, IOException {
        if (probe.isConsumed()) {
            response.setHeader("X-Rate-Limit-Remaining", String.valueOf(probe.getRemainingTokens()));
            filterChain.doFilter(request, response);
        } else {
            long retryAfterSeconds = probe.getNanosToWaitForRefill() / 1_000_000_000;
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setHeader("Retry-After", String.valueOf(retryAfterSeconds));
            response.setHeader("X-Rate-Limit-Remaining", "0");
            objectMapper.writeValue(response.getOutputStream(), Map.of(
                    "success", false,
                    "message", "Too many requests. Please slow down.",
                    "retryAfterSeconds", retryAfterSeconds
            ));
        }
    }

    /**
     * Lazily creates the Bucket4j proxy manager backed by Redis.
     * Returns null if Redis is unreachable (fail-open behaviour).
     * Retries every 30 s so the limiter activates once Redis comes up.
     */
    private LettuceBasedProxyManager<String> acquireProxyManager() {
        if (proxyManager != null) return proxyManager;

        long now = System.currentTimeMillis();
        if (now - lastAttemptMs < RETRY_INTERVAL_MS) return null;

        synchronized (this) {
            if (proxyManager != null) return proxyManager;
            if (System.currentTimeMillis() - lastAttemptMs < RETRY_INTERVAL_MS) return null;
            lastAttemptMs = System.currentTimeMillis();
            try {
                RedisClient redisClient = (RedisClient) connectionFactory.getNativeClient();
                var connection = redisClient.connect(RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE));
                // Without an expiration strategy every bucket key is written with no TTL, so Redis
                // accumulated one permanent key per client IP for as long as the deployment lived.
                // basedOnTimeForRefillingBucketUpToMax only expires a bucket once it would have
                // refilled to full, at which point its state is indistinguishable from a fresh one —
                // so nothing is forgotten that would have still been throttling.
                proxyManager = Bucket4jLettuce.<String>casBasedBuilder(connection)
                        .expirationAfterWrite(ExpirationAfterWriteStrategy
                                .basedOnTimeForRefillingBucketUpToMax(Duration.ofMinutes(5)))
                        .build();
                log.info("Rate limiter connected to Redis");
            } catch (Exception e) {
                log.warn("Redis unavailable — rate limiting disabled, retrying in {}s: {}",
                        RETRY_INTERVAL_MS / 1000, e.getMessage());
            }
        }
        return proxyManager;
    }

    /**
     * The n8n product-integration workflow skips throttling on the product admin paths by presenting
     * the shared service key in the X-Service-Key header. Those are the bulk calls the key exists for.
     * It deliberately reaches nothing else: running ahead of tier selection with no path limit, a
     * leaked key meant unlimited password, OTP and assistant calls, and the workflow signs in through
     * the credential tier at its ordinary limit like everybody else.
     * NOTE: this only skips THROTTLING — the endpoint's JWT auth still applies, so
     * the caller must still be an authenticated admin.
     */
    boolean bypassesThrottle(HttpServletRequest request, String path) {
        return isProductAdminPath(path) && isTrustedService(request);
    }

    private static boolean isProductAdminPath(String path) {
        for (String root : PRODUCT_ADMIN_PATHS) {
            if (path.equals(root) || path.startsWith(root + "/")) {
                return true;
            }
        }
        return false;
    }

    /** Compared in constant time; a blank/unset key disables the bypass. */
    private boolean isTrustedService(HttpServletRequest request) {
        if (rateLimitBypassKey == null || rateLimitBypassKey.isBlank()) return false;
        String provided = request.getHeader("X-Service-Key");
        if (provided == null) return false;
        return MessageDigest.isEqual(
                provided.getBytes(StandardCharsets.UTF_8),
                rateLimitBypassKey.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * A background reload this replica sent itself: the secret header AND a loopback socket, both
     * checked by {@link CatalogueRefreshAuth}. Never true for a request from outside the container.
     */
    private boolean isCatalogueReload(HttpServletRequest request) {
        CatalogueRefreshAuth auth = catalogueRefreshAuth;
        try {
            return auth != null && auth.isInternalRefresh(request);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean isExcluded(String path) {
        // The catalogue version is polled by every open storefront tab, costs a memory read, and
        // behind the proxy every visitor shares one PUBLIC bucket: throttling it would only turn
        // polls into 429s that look like a change to nobody and a failure to the website.
        return path.equals("/api/catalogue/version")
                || path.startsWith("/v3/api-docs")
                || path.startsWith("/swagger-ui")
                || path.startsWith("/webjars")
                || path.startsWith("/css/")
                || path.startsWith("/js/")
                || path.startsWith("/images/")
                || path.startsWith("/actuator/");
    }

    /**
     * Who the bucket belongs to.
     *
     * <p>Admin traffic is keyed on the authenticated admin rather than on the client IP. Every admin
     * reaches the API through the same nginx load balancer, and with
     * {@code app.trust-forwarded-headers=false} (the default) {@link HttpServletRequest#getRemoteAddr()}
     * is the proxy's address — so a single IP-keyed bucket was shared by every admin, every browser
     * tab and every background badge poll on the dashboard. One person's page navigation could
     * therefore 429 someone else's.
     *
     * <p>This filter is an unordered {@code @Component}, so it runs after Spring Security's chain and
     * the principal is populated by then. If it is ever absent — an unauthenticated request, or the
     * filter order changing — this falls back to the IP and behaves exactly as it did before.
     *
     * <p>Every other tier stays IP-keyed. {@code AUTH_SENSITIVE} especially: brute force is a
     * property of where the requests come from, not of whoever the caller claims to be.
     *
     * <p>A private bucket is given only to callers who hold an admin-side authority. {@code
     * /api/admin/**} is merely {@code .authenticated()} in the filter chain — the role check is a
     * method-level {@code @PreAuthorize} that runs in the DispatcherServlet, downstream of every
     * servlet filter — so an ordinary customer's token reaches this limiter and would otherwise mint
     * its own private budget on a path it can only ever be 403'd from. Those callers stay in the
     * shared IP bucket, which is where they were before, so the per-account ceiling is raised only
     * for people who can actually use the dashboard.
     */
    // Package-private so RateLimitingFilterSubjectTest can pin the tier-by-tier behaviour.
    String resolveBucketSubject(RateLimitTier tier, String clientIp) {
        if (tier == RateLimitTier.DISTRIBUTOR) {
            return distributorSubject(clientIp);
        }
        if (tier != RateLimitTier.ADMIN) {
            return clientIp;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return clientIp;
        }
        String name = auth.getName();
        if (name == null || name.isBlank() || "anonymousUser".equals(name)) {
            return clientIp;
        }
        if (!isAdminSide(auth)) {
            return clientIp;
        }
        return "u:" + name;
    }

    /**
     * Whether the caller is a dashboard-side account rather than a shopper.
     *
     * <p>Keyed on {@code ROLE_ADMIN} / {@code ROLE_SUPERADMIN} rather than on the specific job roles
     * (MARKETING, PROCUREMENT, REPAIR, STORE_ADMIN, …) because {@code JwtAuthenticationFilter} derives
     * {@code ROLE_<USER_TYPE>} for every account, so staff carry {@code ROLE_ADMIN} whatever their role
     * is, and a shopper carries {@code ROLE_CUSTOMER}. Enumerating job roles here would silently drop
     * any role added later back into the shared bucket. Suppliers are the exception the filter does not
     * grant {@code ROLE_ADMIN} to, and their product form reads its lookups from this tier.
     */
    private static boolean isAdminSide(Authentication auth) {
        for (var authority : auth.getAuthorities()) {
            String value = authority.getAuthority();
            if ("ROLE_ADMIN".equals(value) || "ROLE_SUPERADMIN".equals(value) || "ROLE_SUPPLIER".equals(value)) {
                return true;
            }
        }
        return false;
    }

    /** A distributor member's own bucket, keyed on the account; anyone else stays on the IP. */
    private static String distributorSubject(String clientIp) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth.getName() == null || "anonymousUser".equals(auth.getName())) {
            return clientIp;
        }
        boolean distributor = auth.getAuthorities().stream()
                .anyMatch(authority -> "ROLE_DISTRIBUTOR".equals(authority.getAuthority()));
        return distributor ? "d:" + auth.getName() : clientIp;
    }

    private static long capacityOf(BucketConfiguration configuration) {
        return configuration.getBandwidths()[0].getCapacity();
    }

    private String resolveClientIp(HttpServletRequest request) {
        // Forwarded headers only count as far as ClientIpResolver is configured to believe them.
        // The leftmost X-Forwarded-For value, which this used to take, is the one the client types,
        // so any caller could get a fresh rate-limit bucket on every request.
        return clientIpResolver.resolve(request);
    }

    RateLimitTier determineTier(String path) {
        // Credential / OTP / password endpoints — strongest throttle (brute force,
        // credential stuffing, OTP guessing, token-setup abuse). Per-account limits are
        // additionally enforced in the service layer (LoginAttemptService / OTP attempts).
        if (path.equals("/auth/signup")
                || path.equals("/auth/signin")
                || path.equals("/auth/verify-otp")
                || path.startsWith("/auth/admin/")            // admin signin/signup/verify-otp
                || path.contains("forgot-password")
                || path.contains("reset-password")
                || path.contains("resend-otp")
                || path.contains("verify-otp")
                // "send-otp" matched none of the patterns above — not "verify-otp", not
                // "resend-otp" — so the one endpoint here that SPENDS MONEY per call sat in
                // a weaker tier than the ones that merely check a code. That is the gap an
                // SMS-pumping attack was run through.
                || path.contains("send-otp")
                || path.startsWith("/api/supplier/auth/")     // supplier login / password setup
                // ...and the APPLY form, which is permitAll and sends an SMS to whatever number it
                // is handed. Only its resend-otp/verify-otp steps matched the patterns above;
                // step-1 creates the application AND sends the first message, so it was sitting in
                // the 300/min public tier with no account required to reach it.
                || path.startsWith("/api/supplier/apply/")
                // The public contact-verification endpoints. /api/verify/phone/start is permitAll
                // and spends money on every call, and its path contains neither "send-otp" nor
                // "verify-otp", so it was falling through to the 300/min public tier.
                || path.startsWith("/api/verify/")
                || path.startsWith("/api/membership/auth/")   // B2B token-gated password setup
                // Distributor sign-in and its invite (set-password) link: credential guessing targets.
                || path.startsWith("/api/distributor/auth/")) {
            return RateLimitTier.AUTH_SENSITIVE;
        }
        // Before the /auth/ catch-all, or refresh lands in AUTH_GENERAL's 10/min — which, with a
        // single shared bucket for the whole platform, logged people out on an ordinary reload.
        // Sign-out sits under the same path because the refresh cookie is only sent there.
        if (path.equals("/auth/refresh") || path.equals("/auth/refresh/logout")) {
            return RateLimitTier.AUTH_REFRESH;
        }
        // Its own bucket. In AUTH_GENERAL it shared one budget with sign-out, the social sign-in callbacks
        // and the two-factor steps under /auth/mfa/, so a script spamming the public partner form could
        // keep every admin from finishing two-factor sign-in.
        if (path.equals("/api/partnership/requests")) {
            return RateLimitTier.PARTNERSHIP_FORM;
        }
        if (path.startsWith("/auth/")) {
            return RateLimitTier.AUTH_GENERAL;
        }
        if (path.startsWith("/api/admin/")) {
            return RateLimitTier.ADMIN;
        }
        // The distributor dashboard: a per-account budget like the staff dashboard's, instead of a share of
        // the platform-wide PUBLIC bucket (every tier but these two is keyed on the proxy's address).
        if (path.startsWith("/api/distributor/")) {
            return RateLimitTier.DISTRIBUTOR;
        }
        // The visitor beacon fires once per page view, so leaving it in the PUBLIC tier would make
        // every page cost two tokens and roughly halve the browsing budget of a shared/NAT'd IP.
        // Its own bucket keeps shoppers browsing freely while still capping beacon abuse.
        if (path.startsWith("/api/analytics/") || path.equals("/api/privacy/consents")) {
            return RateLimitTier.ANALYTICS_BEACON;
        }
        // Every accepted assistant message is a paid model call, so this endpoint is the only one
        // where throttling protects the bill and not just the servers. Its own tier keeps that
        // ceiling well below PUBLIC without making the storefront feel slow around it.
        //
        // Only /chat — not the whole /api/assistant/ prefix. The widget probes /status on every page
        // load to decide whether to render, so putting that in the same bucket would spend the
        // customer's chat budget on browsing and 429 them before they had asked anything.
        if (path.equals("/api/assistant/chat")) {
            return RateLimitTier.ASSISTANT;
        }
        // Paymob's server callback and the signed browser return that forwards it. In PUBLIC they
        // shared one bucket with every shopper on the platform (forwarded headers are untrusted, so
        // the key is the proxy's address), and a 429 there is a paid order that never learns it was
        // paid, with no log line to show it. Throttled still — the webhook is unauthenticated and
        // stores what it rejects — just never starved by browsing.
        if (path.equals("/api/payments/webhook") || path.equals("/api/payments/confirm-redirect")
                || path.equals("/api/payments/stripe/webhook")) {
            return RateLimitTier.PAYMENT_CALLBACK;
        }
        // The public warranty checker. Serials are 60 random bits, so this is not about guessing:
        // it keeps a scraper walking serials out of the shoppers' PUBLIC budget, and theirs out of it.
        if (path.startsWith("/api/warranty/")) {
            return RateLimitTier.WARRANTY_LOOKUP;
        }
        return RateLimitTier.PUBLIC;
    }

    enum RateLimitTier {

        // 5 req/min — brute-force protection on signup/signin/OTP
        AUTH_SENSITIVE {
            
            BucketConfiguration buildConfiguration() {
                return BucketConfiguration.builder()
                        .addLimit(Bandwidth.builder().capacity(5).refillGreedy(5, Duration.ofMinutes(1)).build())
                        .build();
            }
        },

        // 10 req/min — Google OAuth and other auth flows
        AUTH_GENERAL {
            
            BucketConfiguration buildConfiguration() {
                return BucketConfiguration.builder()
                        .addLimit(Bandwidth.builder().capacity(10).refillGreedy(10, Duration.ofMinutes(1)).build())
                        .build();
            }
        },

        // 10 req/min — the public partner application form, apart from every sign-in tier (see determineTier).
        PARTNERSHIP_FORM {

            BucketConfiguration buildConfiguration() {
                return BucketConfiguration.builder()
                        .addLimit(Bandwidth.builder().capacity(10).refillGreedy(10, Duration.ofMinutes(1)).build())
                        .build();
            }
        },

        // 1200 req/min — token refresh, and it needs its own tier.
        //
        // /auth/refresh used to fall into AUTH_GENERAL's 10/min. Because every tier except ADMIN is
        // keyed on the client IP, and app.trust-forwarded-headers is false behind the proxy, that
        // was TEN REFRESHES PER MINUTE FOR THE WHOLE PLATFORM — customers and admins together. The
        // eleventh visitor to reload a page got a 429 on refresh, and a failed refresh is a logout.
        // That is the shape of the "it logs me out when I refresh, on both the website and the
        // dashboard" report.
        //
        // Refresh does not belong with signin and OTP. Those tiers are narrow because they are
        // credential-guessing targets — a caller can try another password or another six-digit
        // code. Refresh presents a 256-bit opaque token that is looked up by hash and rejected if
        // it is unknown, revoked or expired, so guessing is not a threat model and the throttle
        // buys nothing against it. It is here only to bound abuse volume.
        // Raised from 300 because this one number is a budget for the WHOLE PLATFORM, not per
        // person: every tier except ADMIN is keyed on the client IP, and with
        // app.trust-forwarded-headers=false that is the proxy's address, so every storefront
        // visitor, every mobile cold start and every admin draw from the same 300. A refresh that
        // is throttled is a logout on a client that cannot tell 429 from "your session is gone",
        // which is a self-inflicted outage on the one endpoint whose whole job is to KEEP people
        // signed in. Guessing is not the threat model here (see above), so the ceiling exists only
        // to bound abuse volume and there is no reason for it to be tight.
        AUTH_REFRESH {

            BucketConfiguration buildConfiguration() {
                return BucketConfiguration.builder()
                        .addLimit(Bandwidth.builder().capacity(1200).refillGreedy(1200, Duration.ofMinutes(1)).build())
                        .build();
            }
        },

        // 300 req/min per ADMIN — dashboard operations.
        //
        // Was 30, which the dashboard could not live inside. Its shell idles at ~10 req/min per open
        // tab before anyone clicks anything (three Procurement badge counts, the Repair badge and the
        // notification bell, each on a 30s timer), every page load fires several more in parallel
        // (the home page alone makes five), and until this tier became per-admin every admin and
        // every tab drew from the same bucket. Admins were being 429'd for using the dashboard
        // normally.
        //
        // 300/min is ~5 req/s sustained per admin: comfortable for parallel page loads and badge
        // polling, still low enough to stop a runaway client loop.
        ADMIN {

            BucketConfiguration buildConfiguration() {
                return BucketConfiguration.builder()
                        .addLimit(Bandwidth.builder().capacity(300).refillGreedy(300, Duration.ofMinutes(1)).build())
                        .build();
            }
        },

        // 300 req/min per distributor member — the distributor dashboard, sized like the staff dashboard.
        DISTRIBUTOR {

            BucketConfiguration buildConfiguration() {
                return BucketConfiguration.builder()
                        .addLimit(Bandwidth.builder().capacity(300).refillGreedy(300, Duration.ofMinutes(1)).build())
                        .build();
            }
        },

        // 240 req/min — storefront page-view beacon. Higher than PUBLIC because it rides along with
        // browsing rather than replacing it, and cheap to serve (one insert, no reads).
        ANALYTICS_BEACON {

            BucketConfiguration buildConfiguration() {
                return BucketConfiguration.builder()
                        .addLimit(Bandwidth.builder().capacity(240).refillGreedy(240, Duration.ofMinutes(1)).build())
                        .build();
            }
        },

        // 12 req/min — the storefront AI assistant.
        //
        // Sized on how fast a person actually types, not on what the servers could take: a customer
        // in a real conversation sends a message every few seconds at most, so 12/min is generous
        // for them and cuts off a script immediately. It is deliberately far below PUBLIC because
        // every request here costs money at the model provider — this is the one endpoint where the
        // limiter is a spend control, and where failing open would be writing a blank cheque.
        ASSISTANT {

            BucketConfiguration buildConfiguration() {
                return BucketConfiguration.builder()
                        .addLimit(Bandwidth.builder().capacity(12).refillGreedy(12, Duration.ofMinutes(1)).build())
                        .build();
            }
        },

        // 600 req/min — Paymob callbacks and signed payment returns, apart from browsing traffic.
        PAYMENT_CALLBACK {

            BucketConfiguration buildConfiguration() {
                return BucketConfiguration.builder()
                        .addLimit(Bandwidth.builder().capacity(600).refillGreedy(600, Duration.ofMinutes(1)).build())
                        .build();
            }
        },

        // 60 req/min — Dithari's warranty checker. A person checks one card, maybe two; a page of
        // serials a minute is far more than real use and still cheap to serve (one indexed read).
        WARRANTY_LOOKUP {

            BucketConfiguration buildConfiguration() {
                return BucketConfiguration.builder()
                        .addLimit(Bandwidth.builder().capacity(60).refillGreedy(60, Duration.ofMinutes(1)).build())
                        .build();
            }
        },

        // 100 req/min — public product/category/story browsing
        PUBLIC {
            
            BucketConfiguration buildConfiguration() {
                return BucketConfiguration.builder()
                        .addLimit(Bandwidth.builder().capacity(100).refillGreedy(100, Duration.ofMinutes(1)).build())
                        .build();
            }
        };

        abstract BucketConfiguration buildConfiguration();

        /**
         * Auth-sensitive tiers must not fail open when Redis is unavailable.
         *
         * <p>AUTH_REFRESH is deliberately excluded. The others are here because they are
         * credential-guessing targets and brute-force protection matters most during an outage.
         * Refresh is not guessable — it presents a 256-bit opaque token that is validated against
         * the database regardless of any throttle — so failing closed on it buys no security and
         * costs the one thing an outage should not cost: every signed-in user gets logged out the
         * moment Redis blips, on a request that would have been rejected anyway if the token were
         * bad.
         */
        boolean isAuthSensitive() {
            return this == AUTH_SENSITIVE || this == AUTH_GENERAL;
        }

        /**
         * Tiers that fall back to a per-instance in-memory bucket instead of failing open while
         * Redis is down. Auth tiers, because brute-force protection matters most exactly then — the
         * visitor beacon, because it is unauthenticated and every accepted request is an INSERT, so
         * failing open there means an anonymous caller can grow the table without limit — and the
         * assistant, because failing open on it means an anonymous caller can spend money at the
         * model provider for as long as Redis stays down. Reads (PUBLIC, ADMIN) keep failing open:
         * throttling a page of products is not worth an outage.
         */
        boolean needsLocalFallback() {
            // The partner form saves a row and can send an email per request, like the beacon writes one.
            return isAuthSensitive() || this == ANALYTICS_BEACON || this == ASSISTANT || this == PARTNERSHIP_FORM;
        }
    }
}
