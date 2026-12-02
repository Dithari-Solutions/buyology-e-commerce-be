package com.buyology.ecommerce.distributor.company.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.dto.SignInResponse;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.service.AuthService;
import com.buyology.ecommerce.auth.service.LoginAttemptService;
import com.buyology.ecommerce.common.audit.AuditActions;
import com.buyology.ecommerce.common.audit.AuditService;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.utils.EmailValidation;
import com.buyology.ecommerce.common.utils.PasswordPolicy;
import com.buyology.ecommerce.common.utils.PasswordUtils;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.CompanyDtos.InviteDetails;
import com.buyology.ecommerce.distributor.company.CompanyDtos.SetPasswordInput;
import com.buyology.ecommerce.distributor.company.CompanyDtos.SignInInput;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorInviteToken;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.company.repository.DistributorInviteTokenRepository;
import com.buyology.ecommerce.distributor.company.repository.DistributorMemberRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * Sign-in and first password for distributor members. Both end in AuthService.buildSigninResponse, so
 * the shared rules apply unchanged: the Google Authenticator challenge for privileged accounts, the
 * distributor audience and origin check, and the refresh cookie in its own slot.
 */
@Service
public class DistributorAuthService {

    private static final Logger log = LoggerFactory.getLogger(DistributorAuthService.class);
    private static final String INVALID = "Invalid credentials";

    private final AuthService authService;
    private final AuthCredentialRepository credentials;
    private final UserRepository users;
    private final UserRoleRepository userRoles;
    private final LoginAttemptService loginAttempts;
    private final AuditService auditService;
    private final DistributorMemberRepository members;
    private final DistributorCompanyRepository companies;
    private final DistributorInviteTokenRepository tokens;
    private final DistributorAudit audit;

    public DistributorAuthService(AuthService authService, AuthCredentialRepository credentials, UserRepository users,
                                  UserRoleRepository userRoles, LoginAttemptService loginAttempts,
                                  AuditService auditService, DistributorMemberRepository members,
                                  DistributorCompanyRepository companies, DistributorInviteTokenRepository tokens,
                                  DistributorAudit audit) {
        this.authService = authService;
        this.credentials = credentials;
        this.users = users;
        this.userRoles = userRoles;
        this.loginAttempts = loginAttempts;
        this.auditService = auditService;
        this.members = members;
        this.companies = companies;
        this.tokens = tokens;
        this.audit = audit;
    }

    /**
     * Distributor-only sign-in, like the supplier one: anyone else is refused, and so is a member who is
     * not active or whose company is suspended. Wrong email and wrong password answer the same.
     */
    @Transactional
    public ResponseEntity<ApiResponse<SignInResponse>> signin(SignInInput request, HttpServletRequest httpRequest) {
        String email = request == null || request.email() == null ? "" : request.email().trim();
        String password = request == null ? null : request.password();
        if (!EmailValidation.isValid(email) || password == null || password.isEmpty()) {
            return ApiResponse.failure(HttpStatus.BAD_REQUEST, "Email and password are required");
        }
        if (loginAttempts.isLockedOut(email)) {
            return ApiResponse.failure(HttpStatus.TOO_MANY_REQUESTS,
                    "Too many failed attempts. Try again in " + loginAttempts.lockoutDuration().toMinutes() + " minutes.");
        }
        // Case-insensitive: member emails are stored lower case, and a person may type them otherwise.
        List<AuthCredentials> matches = credentials.findAllByEmailIgnoreCase(email).stream()
                .filter(c -> "LOCAL".equalsIgnoreCase(c.getProvider())).toList();
        AuthCredentials login = matches.size() == 1 ? matches.get(0) : null;
        // An invited member has no password yet; BCrypt is never asked to compare against nothing.
        if (login == null || login.getPasswordHash() == null || login.getPasswordHash().isBlank()
                || !PasswordUtils.verifyPassword(password, login.getPasswordHash())) {
            loginAttempts.recordFailure(email);
            auditService.logFailure(AuditActions.AUTH_LOGIN, "AuthCredentials", email, "invalid_credentials");
            return ApiResponse.failure(HttpStatus.UNAUTHORIZED, INVALID);
        }
        loginAttempts.recordSuccess(email);

        Users user = users.findById(login.getUserId()).orElse(null);
        boolean distributor = user != null && userRoles.findRoleNamesByUserId(user.getId()).stream()
                .anyMatch(DistributorTeamService.DISTRIBUTOR_ROLE::equalsIgnoreCase);
        DistributorMember member = user == null ? null : members.findByUserId(user.getId()).orElse(null);
        if (!distributor || member == null) {
            return ApiResponse.failure(HttpStatus.FORBIDDEN, "This sign-in is for distributor accounts only.");
        }
        if (member.getStatus() != DistributorMember.Status.ACTIVE || "SUSPENDED".equals(user.getStatus())) {
            return ApiResponse.failure(HttpStatus.FORBIDDEN, "This team member account is not active.");
        }
        DistributorCompany company = companies.findById(member.getCompanyId()).orElse(null);
        if (company == null || !company.isActive()) {
            return ApiResponse.failure(HttpStatus.FORBIDDEN,
                    "Your company's distributor account is suspended. Please contact Dithari.");
        }
        auditService.logSuccess(AuditActions.AUTH_LOGIN, "AuthCredentials", login.getId().toString());
        return authService.buildSigninResponse(login, httpRequest);
    }

    /** Who an invite link is for, so the set-password page can greet them. */
    @Transactional(readOnly = true)
    public InviteDetails validate(String rawToken) {
        DistributorInviteToken token = usableToken(rawToken);
        DistributorMember member = members.findById(token.getMemberId()).orElseThrow(DistributorService::invalidInvite);
        DistributorCompany company = companies.findById(member.getCompanyId()).orElseThrow(DistributorService::invalidInvite);
        return new InviteDetails(true, member.getEmail(), member.getName(), company.getName(), member.getRole().api(),
                token.getExpiresAt());
    }

    /** Sets the first password from the emailed link and signs the member in (2FA setup comes next). */
    @Transactional
    public ResponseEntity<ApiResponse<SignInResponse>> setPassword(SetPasswordInput request, HttpServletRequest httpRequest) {
        if (request == null) throw DistributorException.invalid("body", "token and password are required");
        try {
            PasswordPolicy.validate(request.password());
        } catch (IllegalArgumentException e) {
            throw DistributorException.badRequest("password_invalid", e.getMessage());
        }
        if (!request.password().equals(request.confirmedPassword())) {
            throw DistributorException.badRequest("password_mismatch", "Passwords do not match");
        }
        DistributorInviteToken token = usableToken(request.token());
        DistributorMember member = members.findById(token.getMemberId()).orElseThrow(DistributorService::invalidInvite);
        if (member.getStatus() != DistributorMember.Status.INVITED) throw DistributorService.invalidInvite();
        DistributorCompany company = companies.findById(member.getCompanyId()).orElseThrow(DistributorService::invalidInvite);
        if (!company.isActive()) {
            throw new DistributorException(HttpStatus.FORBIDDEN, "company_suspended",
                    "Your company's distributor account is suspended. Please contact Dithari.");
        }
        // Through the member's own user id, never an email: the login this link was made for.
        AuthCredentials login = credentials.findByUserId(member.getUserId()).stream()
                .filter(c -> "LOCAL".equalsIgnoreCase(c.getProvider())).findFirst()
                .orElseThrow(DistributorService::invalidInvite);
        Instant now = Instant.now();
        login.setPasswordHash(PasswordUtils.hashPassword(request.password()));
        credentials.save(login);
        token.setUsedAt(now);
        tokens.save(token);
        tokens.closeOpenTokens(member.getId(), now);
        member.setStatus(DistributorMember.Status.ACTIVE);
        member.setJoinedAt(now);
        members.save(member);
        audit.success("DISTRIBUTOR_MEMBER_JOIN", DistributorAudit.MEMBER, member.getId(), "role", member.getRole().api());
        log.info("[DISTRIBUTOR] member {} set their password", member.getId());
        return authService.buildSigninResponse(login, httpRequest);
    }

    private DistributorInviteToken usableToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank() || rawToken.length() > 200) throw DistributorService.invalidInvite();
        DistributorInviteToken token = tokens.findByTokenHash(SecurityUtils.sha256Hex(rawToken.trim()))
                .orElseThrow(DistributorService::invalidInvite);
        if (token.isUsed()) throw DistributorService.invalidInvite();
        if (token.isExpired(Instant.now())) {
            throw new DistributorException(HttpStatus.GONE, "invite_expired",
                    "This invite link has expired. Ask your company owner (or Dithari) to send a new one.");
        }
        return token;
    }

    /** Shared refusals. */
    static final class DistributorService {
        private DistributorService() {
        }

        static DistributorException invalidInvite() {
            return DistributorException.notFound("invite_invalid", "This invite link is not valid or was already used");
        }
    }
}
