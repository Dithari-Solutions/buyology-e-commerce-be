package com.buyology.ecommerce.auth.service;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Optional;
import java.security.SecureRandom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.EmailOtp;
import com.buyology.ecommerce.auth.domain.EmailOtp.OtpType;
import com.buyology.ecommerce.auth.domain.RefreshToken;
import com.buyology.ecommerce.auth.dto.AdminSignUpRequest;
import com.buyology.ecommerce.auth.dto.ForgotPasswordRequest;
import com.buyology.ecommerce.auth.dto.OtpVerifyRequest;
import com.buyology.ecommerce.auth.dto.ResetPasswordRequest;
import com.buyology.ecommerce.auth.dto.SignInRequest;
import com.buyology.ecommerce.auth.dto.SignInResponse;
import com.buyology.ecommerce.auth.dto.SignUpRequest;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.repository.EmailOtpRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.role.PrivilegedAccounts;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.service.EmailService;
import com.buyology.ecommerce.common.utils.EmailValidation;
import com.buyology.ecommerce.common.utils.PasswordPolicy;
import com.buyology.ecommerce.common.utils.PasswordUtils;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.infrastructure.config.OtpProperties;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final String TOO_MANY_WRONG_CODES = "Too many incorrect codes. Please try again later.";

    private final TokenService tokenService;
    private final UserRepository userRepository;
    private final AuthCredentialRepository authCredentialRepository;
    private final EmailOtpRepository emailOtpRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final EmailService emailService;
    private final OtpProperties otpProperties;
    private final UserRoleRepository userRoleRepository;
    private final com.buyology.ecommerce.user.repository.UserProfilesRepository userProfilesRepository;
    private final LoginAttemptService loginAttemptService;
    private final com.buyology.ecommerce.common.audit.AuditService auditService;
    private final MfaService mfaService;
    private final OtpFailureService otpFailureService;
    private final MfaExemptions mfaExemptions;

    // Master switch for mandatory 2FA on privileged logins (MFA_ENABLED). It was switched off because
    // the n8n workflow signs in with a privileged account and cannot type a code; MfaExemptions now
    // covers such service accounts, so this can be on in production.
    private final boolean mfaEnabled;

    private final boolean requireSignupNonce;

    public AuthService(
            TokenService tokenService,
            UserRepository userRepository,
            AuthCredentialRepository authCredentialRepository,
            EmailOtpRepository emailOtpRepository,
            RefreshTokenRepository refreshTokenRepository,
            EmailService emailService,
            OtpProperties otpProperties,
            UserRoleRepository userRoleRepository,
            com.buyology.ecommerce.user.repository.UserProfilesRepository userProfilesRepository,
            LoginAttemptService loginAttemptService,
            com.buyology.ecommerce.common.audit.AuditService auditService,
            MfaService mfaService,
            OtpFailureService otpFailureService,
            MfaExemptions mfaExemptions,
            @org.springframework.beans.factory.annotation.Value("${mfa.enabled:true}") boolean mfaEnabled,
            @org.springframework.beans.factory.annotation.Value("${auth.signup.require-nonce:false}") boolean requireSignupNonce) {
        this.tokenService = tokenService;
        this.userRepository = userRepository;
        this.authCredentialRepository = authCredentialRepository;
        this.emailOtpRepository = emailOtpRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.emailService = emailService;
        this.otpProperties = otpProperties;
        this.userRoleRepository = userRoleRepository;
        this.userProfilesRepository = userProfilesRepository;
        this.loginAttemptService = loginAttemptService;
        this.auditService = auditService;
        this.mfaService = mfaService;
        this.otpFailureService = otpFailureService;
        this.mfaExemptions = mfaExemptions;
        this.mfaEnabled = mfaEnabled;
        this.requireSignupNonce = requireSignupNonce;
    }

    // ── Step 1: Initiate signup ───────────────────────────────────────────────

    @Transactional
    public ResponseEntity<ApiResponse<String>> signup(SignUpRequest request) {

        if (!EmailValidation.isValid(request.getEmail())) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Email is not valid");
        }

        try {
            PasswordPolicy.validate(request.getPassword());
        } catch (IllegalArgumentException e) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, e.getMessage());
        }

        if (!request.getPassword().equals(request.getRepeatedPassword())) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Passwords do not match");
        }

        boolean emailTaken = !authCredentialRepository
                .findAllByEmailAndProvider(request.getEmail(), "LOCAL").isEmpty();
        if (emailTaken) {
            return ApiResponse.failure(HttpStatus.CONFLICT, "An account with this email already exists");
        }

        if (otpFailureService.isBlocked(request.getEmail(), OtpType.SIGNUP)) {
            return ApiResponse.failure(HttpStatus.TOO_MANY_REQUESTS, TOO_MANY_WRONG_CODES);
        }

        // Rate-limit: scoped to SIGNUP type only so a pending password-reset OTP isn't affected.
        // Runs from the newest code whether or not it was used, or spending a code's guesses would
        // free the next one at once.
        Optional<EmailOtp> existingOtp = emailOtpRepository
                .findTopByEmailAndTypeOrderByCreatedAtDesc(request.getEmail(), OtpType.SIGNUP);

        if (existingOtp.isPresent()) {
            EmailOtp otp = existingOtp.get();
            Instant cooldownEnds = otp.getCreatedAt().plus(otpProperties.getResendCooldownSeconds(), ChronoUnit.SECONDS);
            if (!otp.isExpired() && Instant.now().isBefore(cooldownEnds)) {
                long secondsLeft = Instant.now().until(cooldownEnds, ChronoUnit.SECONDS);
                return ApiResponse.failure(HttpStatus.TOO_MANY_REQUESTS,
                        "Please wait " + secondsLeft + " seconds before requesting a new OTP");
            }
        }

        // No other pending signup for this address is touched. Replacing it, password hash included,
        // let an attacker slip a row of their own under a real signup and have the target type in the
        // newest code. Each client now finishes its own row, tied to it by the cookie below. An
        // HttpOnly cookie rather than a response field, because cookie jars echo it unaided, so this
        // needs no client release. The rest of the address's pending rows go when one is verified.
        String signupNonce = newSignupNonce();
        String otpCode = String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));
        EmailOtp newOtp = new EmailOtp();
        newOtp.setType(OtpType.SIGNUP);
        newOtp.setEmail(request.getEmail());
        newOtp.setPasswordHash(PasswordUtils.hashPassword(request.getPassword()));
        newOtp.setPhoneNumber(normaliseSignupPhone(request.getPhoneNumber()));
        newOtp.setOtpCode(otpCode);
        newOtp.setClientNonceHash(SecurityUtils.sha256Hex(signupNonce));
        newOtp.setExpiresAt(Instant.now().plus(otpProperties.getExpiryMinutes(), ChronoUnit.MINUTES));
        emailOtpRepository.save(newOtp);

        try {
            emailService.sendOtpEmail(request.getEmail(), otpCode);
        } catch (RuntimeException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            log.error("Email delivery failed for {}: {}", request.getEmail(), e.getMessage());
            return ApiResponse.failure(HttpStatus.SERVICE_UNAVAILABLE,
                    "Could not deliver the verification email. Please try again later.");
        }

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, tokenService.buildSignupNonceCookieString(
                        signupNonce, Duration.ofMinutes(otpProperties.getExpiryMinutes())))
                .body(new ApiResponse<>(200, "Verification code sent. Please check your inbox.",
                        "OTP sent to " + request.getEmail()));
    }

    private static String newSignupNonce() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * The pending signup this request may finish.
     *
     * <p>The client's own row, when it holds the cookie from {@code /auth/signup}. With no cookie, the
     * newest row, which is the transition path for a build whose cookie jar did not keep it, until
     * {@code auth.signup.require-nonce} closes it. A row tied to another client is never the answer to a
     * request that presented a cookie: that is the code being entered in the wrong place.
     */
    private Optional<EmailOtp> pendingSignupFor(String email, HttpServletRequest httpRequest) {
        String nonce = signupNonceFrom(httpRequest);
        if (nonce != null) {
            Optional<EmailOtp> own = emailOtpRepository
                    .findTopByEmailAndUsedFalseAndTypeAndClientNonceHashOrderByCreatedAtDesc(
                            email, OtpType.SIGNUP, SecurityUtils.sha256Hex(nonce));
            if (own.isPresent()) {
                return own;
            }
        }
        if (requireSignupNonce) {
            return Optional.empty();
        }
        Optional<EmailOtp> newest = emailOtpRepository
                .findTopByEmailAndUsedFalseAndTypeOrderByCreatedAtDesc(email, OtpType.SIGNUP);
        if (nonce != null && newest.isPresent() && newest.get().getClientNonceHash() != null) {
            return Optional.empty();
        }
        if (nonce == null) {
            log.info("[AUTH] verify-otp arrived without the signup cookie");
        }
        return newest;
    }

    private static String signupNonceFrom(HttpServletRequest httpRequest) {
        Cookie[] cookies = httpRequest.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (TokenService.SIGNUP_NONCE_COOKIE.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    /**
     * Spends one guess on a code before it is compared, or returns false when none are left.
     *
     * <p>Atomic because reading the count and writing it back let a parallel burst share one guess,
     * and so spend far more than five.
     */
    private boolean claimGuess(EmailOtp otp) {
        return emailOtpRepository.claimAttempt(otp.getId(), EmailOtp.MAX_ATTEMPTS) > 0;
    }

    /** What is left after the guess just claimed, which the entity loaded before the claim does not show. */
    private static int guessesLeft(EmailOtp otp) {
        return EmailOtp.MAX_ATTEMPTS - otp.getAttempts() - 1;
    }

    // ── Step 2: Verify OTP — create account, return tokens ───────────────────

    @Transactional
    public ResponseEntity<ApiResponse<SignInResponse>> verifyOtp(
            OtpVerifyRequest request, HttpServletRequest httpRequest) {

        if (!EmailValidation.isValid(request.getEmail())) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Email is not valid");
        }

        if (request.getOtpCode() == null || request.getOtpCode().isBlank()) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "OTP code is required");
        }

        if (otpFailureService.isBlocked(request.getEmail(), OtpType.SIGNUP)) {
            return ApiResponse.failure(HttpStatus.TOO_MANY_REQUESTS, TOO_MANY_WRONG_CODES);
        }

        Optional<EmailOtp> otpRecord = pendingSignupFor(request.getEmail(), httpRequest);

        if (otpRecord.isEmpty()) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST,
                    "No pending verification found. Please sign up again.");
        }

        EmailOtp otp = otpRecord.get();

        if (otp.isExpired()) {
            otp.setUsed(true);
            emailOtpRepository.save(otp);
            return ApiResponse.failure(HttpStatus.GONE,
                    "OTP has expired. Please sign up again to receive a new code.");
        }

        if (otp.isMaxAttemptsReached() || !claimGuess(otp)) {
            otp.setUsed(true);
            emailOtpRepository.save(otp);
            return ApiResponse.failure(HttpStatus.TOO_MANY_REQUESTS,
                    "Too many incorrect attempts. Please sign up again.");
        }

        if (!otp.getOtpCode().equals(request.getOtpCode())) {
            otpFailureService.recordFailure(request.getEmail(), OtpType.SIGNUP);
            return ApiResponse.failure(HttpStatus.UNAUTHORIZED,
                    "Invalid OTP. " + guessesLeft(otp) + " attempt(s) remaining.");
        }

        otp.setUsed(true);
        emailOtpRepository.save(otp);

        // Other clients can hold pending rows for this address, and a second LOCAL login would lock
        // both accounts out of sign-in, so only the first to verify becomes an account.
        if (!authCredentialRepository.findAllByEmailAndProvider(otp.getEmail(), "LOCAL").isEmpty()) {
            return ApiResponse.failure(HttpStatus.CONFLICT, "An account with this email already exists");
        }
        emailOtpRepository.invalidateAllForEmailAndType(otp.getEmail(), OtpType.SIGNUP);
        otpFailureService.clear(otp.getEmail(), OtpType.SIGNUP);

        Users newUser = new Users();
        newUser.setUserType(Users.UserType.CUSTOMER);
        newUser.setIsGuest(false);
        newUser.setStatus("ACTIVE");
        newUser.setRegistrationIp(extractClientIp(httpRequest));
        newUser.setRegistrationDevice(extractDeviceInfo(httpRequest));
        userRepository.save(newUser);

        AuthCredentials credentials = new AuthCredentials();
        credentials.setUserId(newUser.getId());
        credentials.setEmail(otp.getEmail());
        credentials.setPasswordHash(otp.getPasswordHash());
        credentials.setProvider("LOCAL");
        credentials.setPhoneNumber(otp.getPhoneNumber());
        credentials.setPhoneVerified(otp.getPhoneNumber() != null);
        credentials.setIsActive(true);
        authCredentialRepository.save(credentials);

        // Create the profile row up-front so cart/order flows never hit "User profile not
        // found" before the user first opens their profile page.
        com.buyology.ecommerce.user.domain.UserProfiles profile = new com.buyology.ecommerce.user.domain.UserProfiles();
        profile.setUser(newUser);
        profile.setPhoneNumber(otp.getPhoneNumber());
        userProfilesRepository.save(profile);

        emailService.sendRegistrationSuccessEmail(otp.getEmail());
        // Separately email the public WELCOME10 first-order promo (10% off, one-time per
        // customer, valid 7 days from signup, excludes laptops — see WelcomePromoSeeder).
        // Best-effort/@Async — never blocks signup.
        emailService.sendPromoCodeEmail(otp.getEmail(), "WELCOME10",
                "Welcome to Dithari! Here's 10% off — one-time use, valid for 7 days. Applies to everything except laptops.");

        return buildSigninResponse(credentials, httpRequest);
    }

    static String normaliseSignupPhone(String raw) {
        if (raw == null) return null;
        String phone = raw.trim().replaceAll("[ ()\\-.]", "");
        if (!phone.matches("\\+?[0-9]{7,15}")) {
            throw new IllegalArgumentException("Enter a valid phone number including its country code.");
        }
        return phone;
    }

    // ── Admin Signup ──────────────────────────────────────────────────────────

    @Transactional
    public ResponseEntity<ApiResponse<String>> adminSignup(AdminSignUpRequest request) {

        if (request.getFirstName() == null || request.getFirstName().isBlank()) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "First name is required");
        }

        if (request.getLastName() == null || request.getLastName().isBlank()) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Last name is required");
        }

        if (!EmailValidation.isValid(request.getEmail())) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Email is not valid");
        }

        try {
            PasswordPolicy.validate(request.getPassword());
        } catch (IllegalArgumentException e) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, e.getMessage());
        }

        if (!request.getPassword().equals(request.getRepeatedPassword())) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Passwords do not match");
        }

        boolean emailTaken = !authCredentialRepository
                .findAllByEmailAndProvider(request.getEmail(), "LOCAL").isEmpty();
        if (emailTaken) {
            return ApiResponse.failure(HttpStatus.CONFLICT, "An account with this email already exists");
        }

        Optional<EmailOtp> existingOtp = emailOtpRepository
                .findTopByEmailAndUsedFalseAndTypeOrderByCreatedAtDesc(request.getEmail(), OtpType.SIGNUP);

        if (existingOtp.isPresent()) {
            EmailOtp otp = existingOtp.get();
            Instant cooldownEnds = otp.getCreatedAt().plus(otpProperties.getResendCooldownSeconds(), ChronoUnit.SECONDS);
            if (!otp.isExpired() && Instant.now().isBefore(cooldownEnds)) {
                long secondsLeft = Instant.now().until(cooldownEnds, ChronoUnit.SECONDS);
                return ApiResponse.failure(HttpStatus.TOO_MANY_REQUESTS,
                        "Please wait " + secondsLeft + " seconds before requesting a new OTP");
            }
        }

        emailOtpRepository.invalidateAllForEmailAndType(request.getEmail(), OtpType.SIGNUP);

        String otpCode = String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));
        EmailOtp newOtp = new EmailOtp();
        newOtp.setType(OtpType.SIGNUP);
        newOtp.setEmail(request.getEmail());
        newOtp.setPasswordHash(PasswordUtils.hashPassword(request.getPassword()));
        newOtp.setFirstName(request.getFirstName());
        newOtp.setLastName(request.getLastName());
        newOtp.setOtpCode(otpCode);
        newOtp.setExpiresAt(Instant.now().plus(otpProperties.getExpiryMinutes(), ChronoUnit.MINUTES));
        emailOtpRepository.save(newOtp);

        try {
            emailService.sendOtpEmail(request.getEmail(), otpCode);
        } catch (RuntimeException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            log.error("Email delivery failed for {}: {}", request.getEmail(), e.getMessage());
            return ApiResponse.failure(HttpStatus.SERVICE_UNAVAILABLE,
                    "Could not deliver the verification email. Please try again later.");
        }

        return ApiResponse.success("OTP sent to " + request.getEmail(),
                "Verification code sent. Please check your inbox.");
    }

    @Transactional
    public ResponseEntity<ApiResponse<SignInResponse>> adminVerifyOtp(
            OtpVerifyRequest request, HttpServletRequest httpRequest) {

        if (!EmailValidation.isValid(request.getEmail())) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Email is not valid");
        }

        if (request.getOtpCode() == null || request.getOtpCode().isBlank()) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "OTP code is required");
        }

        Optional<EmailOtp> otpRecord = emailOtpRepository
                .findTopByEmailAndUsedFalseAndTypeOrderByCreatedAtDesc(request.getEmail(), OtpType.SIGNUP);

        if (otpRecord.isEmpty()) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST,
                    "No pending verification found. Please sign up again.");
        }

        EmailOtp otp = otpRecord.get();

        if (otp.isExpired()) {
            otp.setUsed(true);
            emailOtpRepository.save(otp);
            return ApiResponse.failure(HttpStatus.GONE,
                    "OTP has expired. Please sign up again to receive a new code.");
        }

        if (otp.isMaxAttemptsReached() || !claimGuess(otp)) {
            otp.setUsed(true);
            emailOtpRepository.save(otp);
            return ApiResponse.failure(HttpStatus.TOO_MANY_REQUESTS,
                    "Too many incorrect attempts. Please sign up again.");
        }

        if (!otp.getOtpCode().equals(request.getOtpCode())) {
            return ApiResponse.failure(HttpStatus.UNAUTHORIZED,
                    "Invalid OTP. " + guessesLeft(otp) + " attempt(s) remaining.");
        }

        otp.setUsed(true);
        emailOtpRepository.save(otp);

        Users newUser = new Users();
        newUser.setFirstName(otp.getFirstName());
        newUser.setLastName(otp.getLastName());
        newUser.setUserType(Users.UserType.ADMIN);
        newUser.setIsGuest(false);
        newUser.setStatus("ACTIVE");
        newUser.setRegistrationIp(extractClientIp(httpRequest));
        newUser.setRegistrationDevice(extractDeviceInfo(httpRequest));
        userRepository.save(newUser);

        AuthCredentials credentials = new AuthCredentials();
        credentials.setUserId(newUser.getId());
        credentials.setEmail(otp.getEmail());
        credentials.setPasswordHash(otp.getPasswordHash());
        credentials.setProvider("LOCAL");
        credentials.setIsActive(true);
        authCredentialRepository.save(credentials);

        // An ADMIN account with no role rows: the legacy, full-dashboard kind.
        auditService.logSuccess(com.buyology.ecommerce.common.audit.AuditActions.ADMIN_CREATE,
                com.buyology.ecommerce.common.audit.AuditActions.USERS, newUser.getId().toString(),
                com.buyology.ecommerce.common.audit.AuditDetails.of(
                        com.buyology.ecommerce.common.audit.AuditDetails.TO, Users.UserType.ADMIN.name()));

        emailService.sendRegistrationSuccessEmail(otp.getEmail());

        // No session for the new account. The caller is the signed-in superadmin who created it, so
        // signing in here put the NEW admin's refresh cookie in the superadmin's browser (the next
        // refresh swapped who they were), and minted a session nobody had authenticated for. With
        // two-factor sign-in on it handed the superadmin the new admin's enrolment ticket as well.
        // The new admin signs in at the dashboard with their own password and sets up their own
        // authenticator there.
        return ApiResponse.success(null,
                "Admin account created. They can now sign in to the dashboard with their own password.");
    }

    // ── Signin ────────────────────────────────────────────────────────────────

    @Transactional
    public ResponseEntity<ApiResponse<SignInResponse>> signin(
            SignInRequest request, HttpServletRequest httpRequest) {
        try {
            if (!EmailValidation.isValid(request.getEmail())) {
                return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Email is not valid");
            }

            if (loginAttemptService.isLockedOut(request.getEmail())) {
                return ApiResponse.failure(HttpStatus.TOO_MANY_REQUESTS,
                        "Too many failed attempts. Try again in "
                                + loginAttemptService.lockoutDuration().toMinutes() + " minutes.");
            }

            Optional<AuthCredentials> existing = authCredentialRepository
                    .findByEmailAndProvider(request.getEmail(), "LOCAL");
            if (existing.isEmpty()) {
                // Customer sign-in surfaces "no account" so the app can prompt to sign up.
                loginAttemptService.recordFailure(request.getEmail());
                auditService.logFailure("AUTH_LOGIN", "AuthCredentials", request.getEmail(), "email_not_registered");
                return ApiResponse.failure(HttpStatus.NOT_FOUND,
                        "No account found with this email. Please sign up first.");
            }

            AuthCredentials authCredentials = existing.get();

            if (!PasswordUtils.verifyPassword(request.getPassword(), authCredentials.getPasswordHash())) {
                loginAttemptService.recordFailure(request.getEmail());
                auditService.logFailure("AUTH_LOGIN", "AuthCredentials", request.getEmail(), "invalid_credentials");
                return ApiResponse.failure(HttpStatus.UNAUTHORIZED, "Invalid credentials");
            }

            var user = userRepository.findById(authCredentials.getUserId()).orElse(null);
            if (user != null && "SUSPENDED".equals(user.getStatus())) {
                return ApiResponse.failure(HttpStatus.FORBIDDEN,
                        "Your account has been suspended. Please contact support.");
            }

            loginAttemptService.recordSuccess(request.getEmail());
            auditService.logSuccess("AUTH_LOGIN", "AuthCredentials", authCredentials.getId().toString());
            return buildSigninResponse(authCredentials, httpRequest);

        } catch (Exception e) {
            log.error("Signin failed for {}: {}", request.getEmail(), e.getMessage(), e);
            return ApiResponse.failure(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong during signin");
        }
    }

    // ── Admin signin (rejects non-ADMIN users) ───────────────────────────────

    @Transactional
    public ResponseEntity<ApiResponse<SignInResponse>> adminSignin(
            SignInRequest request, HttpServletRequest httpRequest) {
        try {
            if (!EmailValidation.isValid(request.getEmail())) {
                return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Email is not valid");
            }

            if (loginAttemptService.isLockedOut(request.getEmail())) {
                return ApiResponse.failure(HttpStatus.TOO_MANY_REQUESTS,
                        "Too many failed attempts. Try again in "
                                + loginAttemptService.lockoutDuration().toMinutes() + " minutes.");
            }

            Optional<AuthCredentials> existing = authCredentialRepository
                    .findByEmailAndProvider(request.getEmail(), "LOCAL");
            if (existing.isEmpty()) {
                loginAttemptService.recordFailure(request.getEmail());
                auditService.logFailure("AUTH_LOGIN", "AuthCredentials", request.getEmail(), "invalid_credentials");
                return ApiResponse.failure(HttpStatus.UNAUTHORIZED, "Invalid credentials");
            }

            AuthCredentials authCredentials = existing.get();

            if (!PasswordUtils.verifyPassword(request.getPassword(), authCredentials.getPasswordHash())) {
                loginAttemptService.recordFailure(request.getEmail());
                auditService.logFailure("AUTH_LOGIN", "AuthCredentials", request.getEmail(), "invalid_credentials");
                return ApiResponse.failure(HttpStatus.UNAUTHORIZED, "Invalid credentials");
            }
            loginAttemptService.recordSuccess(request.getEmail());

            Users user = userRepository.findById(authCredentials.getUserId()).orElse(null);
            if (user == null) {
                return ApiResponse.failure(HttpStatus.UNAUTHORIZED, "Invalid credentials");
            }

            if (user.getUserType() != Users.UserType.ADMIN) {
                // Vague message — don't reveal that the customer account exists
                return ApiResponse.failure(HttpStatus.FORBIDDEN,
                        "This account is not authorized to access the admin dashboard.");
            }

            // Suppliers must use /auth/supplier/signin; admin endpoint is non-supplier admins only.
            var adminRoleNames = userRoleRepository.findRoleNamesByUserId(user.getId());
            boolean isSupplier = adminRoleNames.stream().anyMatch("SUPPLIER"::equalsIgnoreCase);
            if (isSupplier) {
                return ApiResponse.failure(HttpStatus.FORBIDDEN,
                        "Supplier accounts must sign in via the supplier login.");
            }
            // Distributor team members are user-type ADMIN accounts too; theirs is the distributor login.
            if (PrivilegedAccounts.isDistributorOnly(adminRoleNames)) {
                return ApiResponse.failure(HttpStatus.FORBIDDEN,
                        "Distributor accounts must sign in at the distributor dashboard.");
            }

            if ("SUSPENDED".equals(user.getStatus())) {
                return ApiResponse.failure(HttpStatus.FORBIDDEN,
                        "Your account has been suspended. Please contact support.");
            }

            return buildSigninResponse(authCredentials, httpRequest);

        } catch (Exception e) {
            log.error("Admin signin failed for {}: {}", request.getEmail(), e.getMessage(), e);
            return ApiResponse.failure(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong during signin");
        }
    }

    // ── Supplier signin (rejects anyone without the SUPPLIER role) ──────────

    @Transactional
    public ResponseEntity<ApiResponse<SignInResponse>> supplierSignin(
            SignInRequest request, HttpServletRequest httpRequest) {
        try {
            if (!EmailValidation.isValid(request.getEmail())) {
                return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Email is not valid");
            }

            if (loginAttemptService.isLockedOut(request.getEmail())) {
                return ApiResponse.failure(HttpStatus.TOO_MANY_REQUESTS,
                        "Too many failed attempts. Try again in "
                                + loginAttemptService.lockoutDuration().toMinutes() + " minutes.");
            }

            Optional<AuthCredentials> existing = authCredentialRepository
                    .findByEmailAndProvider(request.getEmail(), "LOCAL");
            if (existing.isEmpty()) {
                loginAttemptService.recordFailure(request.getEmail());
                auditService.logFailure("AUTH_LOGIN", "AuthCredentials", request.getEmail(), "invalid_credentials");
                return ApiResponse.failure(HttpStatus.UNAUTHORIZED, "Invalid credentials");
            }

            AuthCredentials authCredentials = existing.get();

            if (!PasswordUtils.verifyPassword(request.getPassword(), authCredentials.getPasswordHash())) {
                loginAttemptService.recordFailure(request.getEmail());
                auditService.logFailure("AUTH_LOGIN", "AuthCredentials", request.getEmail(), "invalid_credentials");
                return ApiResponse.failure(HttpStatus.UNAUTHORIZED, "Invalid credentials");
            }
            loginAttemptService.recordSuccess(request.getEmail());

            Users user = userRepository.findById(authCredentials.getUserId()).orElse(null);
            if (user == null) {
                return ApiResponse.failure(HttpStatus.UNAUTHORIZED, "Invalid credentials");
            }

            boolean isSupplier = userRoleRepository.findRoleNamesByUserId(user.getId())
                    .stream().anyMatch("SUPPLIER"::equalsIgnoreCase);
            if (!isSupplier) {
                return ApiResponse.failure(HttpStatus.FORBIDDEN,
                        "This endpoint is for supplier accounts only.");
            }

            if ("SUSPENDED".equals(user.getStatus())) {
                return ApiResponse.failure(HttpStatus.FORBIDDEN,
                        "Your account has been suspended. Please contact support.");
            }

            return buildSigninResponse(authCredentials, httpRequest);

        } catch (Exception e) {
            log.error("Supplier signin failed for {}: {}", request.getEmail(), e.getMessage(), e);
            return ApiResponse.failure(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong during signin");
        }
    }

    // ── Forgot Password — Step 1: Send reset OTP ─────────────────────────────

    @Transactional
    public ResponseEntity<ApiResponse<String>> forgotPassword(ForgotPasswordRequest request) {

        if (!EmailValidation.isValid(request.getEmail())) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Email is not valid");
        }

        // Intentionally vague: don't reveal whether the email is registered
        // to prevent user-enumeration attacks.
        Optional<AuthCredentials> existing = authCredentialRepository
                .findByEmailAndProvider(request.getEmail(), "LOCAL");

        if (existing.isEmpty()) {
            // Return the same 200 OK so the caller can't tell if the email exists
            return ApiResponse.success(null,
                    "If this email is registered, a reset code has been sent.");
        }

        if (otpFailureService.isBlocked(request.getEmail(), OtpType.PASSWORD_RESET)) {
            return ApiResponse.failure(HttpStatus.TOO_MANY_REQUESTS, TOO_MANY_WRONG_CODES);
        }

        // Rate-limit: scoped to PASSWORD_RESET type only. Runs from the newest code whether or not it
        // was used, or spending a code's guesses would free the next one at once.
        Optional<EmailOtp> existingOtp = emailOtpRepository
                .findTopByEmailAndTypeOrderByCreatedAtDesc(request.getEmail(), OtpType.PASSWORD_RESET);

        if (existingOtp.isPresent()) {
            EmailOtp otp = existingOtp.get();
            Instant cooldownEnds = otp.getCreatedAt().plus(otpProperties.getResendCooldownSeconds(), ChronoUnit.SECONDS);
            if (!otp.isExpired() && Instant.now().isBefore(cooldownEnds)) {
                long secondsLeft = Instant.now().until(cooldownEnds, ChronoUnit.SECONDS);
                return ApiResponse.failure(HttpStatus.TOO_MANY_REQUESTS,
                        "Please wait " + secondsLeft + " seconds before requesting a new reset code");
            }
        }

        // Invalidate any previous unused reset OTPs for this email
        emailOtpRepository.invalidateAllForEmailAndType(request.getEmail(), OtpType.PASSWORD_RESET);

        String otpCode = String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));
        EmailOtp newOtp = new EmailOtp();
        newOtp.setType(OtpType.PASSWORD_RESET);
        newOtp.setEmail(request.getEmail());
        // passwordHash is not needed for PASSWORD_RESET — entity default ("") satisfies NOT NULL
        newOtp.setOtpCode(otpCode);
        newOtp.setExpiresAt(Instant.now().plus(otpProperties.getExpiryMinutes(), ChronoUnit.MINUTES));
        emailOtpRepository.save(newOtp);

        try {
            emailService.sendPasswordResetOtpEmail(request.getEmail(), otpCode);
        } catch (RuntimeException e) {
            TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            log.error("Password reset email delivery failed for {}: {}", request.getEmail(), e.getMessage());
            return ApiResponse.failure(HttpStatus.SERVICE_UNAVAILABLE,
                    "Could not deliver the reset email. Please try again later.");
        }

        return ApiResponse.success(null,
                "If this email is registered, a reset code has been sent.");
    }

    // ── Forgot Password — Step 2: Verify OTP + set new password ──────────────

    @Transactional
    public ResponseEntity<ApiResponse<String>> resetPassword(ResetPasswordRequest request) {

        if (!EmailValidation.isValid(request.getEmail())) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Email is not valid");
        }

        if (request.getOtpCode() == null || request.getOtpCode().isBlank()) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Reset code is required");
        }

        try {
            PasswordPolicy.validate(request.getNewPassword());
        } catch (IllegalArgumentException e) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, e.getMessage());
        }

        if (!request.getNewPassword().equals(request.getRepeatPassword())) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Passwords do not match");
        }

        if (otpFailureService.isBlocked(request.getEmail(), OtpType.PASSWORD_RESET)) {
            return ApiResponse.failure(HttpStatus.TOO_MANY_REQUESTS, TOO_MANY_WRONG_CODES);
        }

        Optional<EmailOtp> otpRecord = emailOtpRepository
                .findTopByEmailAndUsedFalseAndTypeOrderByCreatedAtDesc(request.getEmail(), OtpType.PASSWORD_RESET);

        if (otpRecord.isEmpty()) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST,
                    "No pending reset found. Please request a new reset code.");
        }

        EmailOtp otp = otpRecord.get();

        if (otp.isExpired()) {
            otp.setUsed(true);
            emailOtpRepository.save(otp);
            return ApiResponse.failure(HttpStatus.GONE,
                    "Reset code has expired. Please request a new one.");
        }

        if (otp.isMaxAttemptsReached() || !claimGuess(otp)) {
            otp.setUsed(true);
            emailOtpRepository.save(otp);
            return ApiResponse.failure(HttpStatus.TOO_MANY_REQUESTS,
                    "Too many incorrect attempts. Please request a new reset code.");
        }

        if (!otp.getOtpCode().equals(request.getOtpCode())) {
            otpFailureService.recordFailure(request.getEmail(), OtpType.PASSWORD_RESET);
            return ApiResponse.failure(HttpStatus.UNAUTHORIZED,
                    "Invalid code. " + guessesLeft(otp) + " attempt(s) remaining.");
        }

        // OTP is valid — consume it immediately to prevent replay
        otp.setUsed(true);
        emailOtpRepository.save(otp);

        Optional<AuthCredentials> existing = authCredentialRepository
                .findByEmailAndProvider(request.getEmail(), "LOCAL");

        if (existing.isEmpty()) {
            // This path is theoretically unreachable (forgotPassword already checked),
            // but handled defensively.
            return ApiResponse.failure(HttpStatus.NOT_FOUND, "Account not found");
        }

        AuthCredentials credentials = existing.get();

        // Update the password
        credentials.setPasswordHash(PasswordUtils.hashPassword(request.getNewPassword()));
        credentials.setTokenVersion(credentials.getTokenVersion() + 1);
        authCredentialRepository.save(credentials);

        // Revoke all active refresh tokens so every device must re-authenticate
        int revoked = refreshTokenRepository.revokeSessions(
                credentials, RefreshToken.RevokeReason.PASSWORD_RESET, Instant.now());
        log.info("Revoked {} active refresh token(s) for {} after password reset", revoked, request.getEmail());
        otpFailureService.clear(request.getEmail(), OtpType.PASSWORD_RESET);

        return ApiResponse.success(null, "Password reset successfully. Please sign in with your new password.");
    }

    // ── Shared token issuance ─────────────────────────────────────────────────

    public ResponseEntity<ApiResponse<SignInResponse>> buildSigninResponse(
            AuthCredentials credentials, HttpServletRequest httpRequest) {
        return buildSigninResponse(credentials, httpRequest, false);
    }

    /**
     * Issues the access token + refresh cookie for a successful authentication.
     *
     * Privileged accounts (admins, suppliers) are gated by two-factor auth: unless
     * {@code mfaSatisfied} is true (i.e. the caller has just verified a TOTP code),
     * this returns an MFA challenge instead of tokens — either "setup required"
     * (mandatory, not yet enrolled) or "verification required" (already enrolled).
     * Non-privileged (customer) accounts are never gated.
     */
    public ResponseEntity<ApiResponse<SignInResponse>> buildSigninResponse(
            AuthCredentials credentials, HttpServletRequest httpRequest, boolean mfaSatisfied) {

        String audience = extractAudience(httpRequest);

        // A dashboard session may only be started from a dashboard host. Every site on the CORS list can
        // send X-Client-Type: dashboard with credentials, so the header alone proves nothing.
        if ("dashboard".equals(audience) && httpRequest != null
                && !tokenService.isDashboardOrigin(httpRequest.getHeader(HttpHeaders.ORIGIN))) {
            return ApiResponse.failure(HttpStatus.FORBIDDEN,
                    "Dashboard sessions are only available from the dashboard");
        }
        // The same for the distributor dashboard, against its own origins.
        if ("distributor".equals(audience) && httpRequest != null
                && !tokenService.isDistributorOrigin(httpRequest.getHeader(HttpHeaders.ORIGIN))) {
            return ApiResponse.failure(HttpStatus.FORBIDDEN,
                    "Distributor sessions are only available from the distributor dashboard");
        }

        // Privileged accounts (admins, suppliers) may only sign in from the dashboard; distributor team
        // members only from the distributor dashboard, and nobody else from there.
        var userOpt = userRepository.findById(credentials.getUserId());
        var roleNames = userRoleRepository.findRoleNamesByUserId(credentials.getUserId());
        boolean privileged = PrivilegedAccounts.isPrivileged(
                userOpt.map(Users::getUserType).orElse(null), roleNames);
        boolean distributorOnly = PrivilegedAccounts.isDistributorOnly(roleNames);
        if (distributorOnly && !"distributor".equals(audience)) {
            return ApiResponse.failure(HttpStatus.FORBIDDEN,
                    "This account may only sign in from the distributor dashboard");
        }
        if (!distributorOnly && "distributor".equals(audience)) {
            return ApiResponse.failure(HttpStatus.FORBIDDEN,
                    "This account cannot sign in to the distributor dashboard");
        }
        if (privileged && !distributorOnly && !"dashboard".equals(audience)) {
            return ApiResponse.failure(HttpStatus.FORBIDDEN,
                    "This account may only sign in from the admin dashboard");
        }

        // Mandatory 2FA for privileged accounts. Until the second factor is verified
        // we hand back a short-lived challenge ticket instead of a session.
        // Skipped entirely when mfa.enabled=false. A listed service account that also presents the
        // exempt key (MfaExemptions) gets its session without a code, and every such sign-in is audited.
        if (mfaEnabled && privileged && !mfaSatisfied) {
            if (mfaExemptions.isExempt(credentials, roleNames, httpRequest)) {
                auditService.logSuccess(com.buyology.ecommerce.common.audit.AuditActions.MFA_EXEMPT_SIGNIN,
                        com.buyology.ecommerce.common.audit.AuditActions.USERS, credentials.getUserId().toString());
                log.info("[MFA] Exempt service account {} signed in without an authenticator code",
                        credentials.getUserId());
            } else {
                SignInResponse challenge = mfaService.buildChallenge(credentials);
                String message = Boolean.TRUE.equals(challenge.getMfaSetupRequired())
                        ? "Two-factor authentication setup required"
                        : "Two-factor authentication code required";
                return ResponseEntity.ok(new ApiResponse<>(200, message, challenge));
            }
        }

        userRepository.findById(credentials.getUserId()).ifPresent(user -> {
            user.setLastLoginAt(Instant.now());
            userRepository.save(user);
        });

        // The audience is stamped on the refresh token so a later rotation re-mints for the SAME
        // client. Without it, a refresh that omitted X-Client-Type downgraded an admin's token to
        // "web" — an audience JwtAuthenticationFilter refuses for privileged accounts — and the
        // dashboard signed them out on an ordinary page reload.
        var refreshToken = tokenService.generateRefreshToken(
                credentials, extractDeviceInfo(httpRequest), audience);
        // The access token names the session the refresh token starts, so what a device registers with
        // it (its push token) can be removed when that session signs out, even after it has expired.
        String accessToken = tokenService.generateAccessToken(credentials, audience,
                refreshToken == null || refreshToken.token() == null ? null : refreshToken.token().getFamilyId());
        // Into the cookie slot belonging to THIS client. The dashboard has its own, so signing in to
        // the storefront in the same browser no longer overwrites an admin's dashboard session.
        String cookieHeader = tokenService.buildRefreshTokenCookieString(refreshToken.rawValue(), audience);

        SignInResponse body = new SignInResponse(accessToken, tokenService.getAccessTokenExpirySeconds());

        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookieHeader)
                .body(new ApiResponse<>(200, "Signin successful", body));
    }

    private String extractAudience(HttpServletRequest request) {
        if (request == null) return "web";
        String header = request.getHeader("X-Client-Type");
        if (header == null || header.isBlank()) return "web";
        String normalized = header.trim().toLowerCase();
        return switch (normalized) {
            case "dashboard", "distributor", "web", "mobile" -> normalized;
            default -> "web";
        };
    }

    public String extractDeviceInfo(HttpServletRequest request) {
        String ua = request.getHeader("User-Agent");
        if (ua == null) return null;
        return ua.length() > 500 ? ua.substring(0, 500) : ua;
    }

    private String extractClientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].strip();
        }
        return request.getRemoteAddr();
    }
}
