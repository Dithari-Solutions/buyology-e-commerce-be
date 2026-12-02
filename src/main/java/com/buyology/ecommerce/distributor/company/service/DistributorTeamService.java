package com.buyology.ecommerce.distributor.company.service;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.domain.RefreshToken;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.auth.repository.RefreshTokenRepository;
import com.buyology.ecommerce.common.utils.EmailValidation;
import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DistributorMailer;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.CompanyDtos.TeamMemberView;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorInviteToken;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.company.repository.DistributorInviteTokenRepository;
import com.buyology.ecommerce.distributor.company.repository.DistributorMemberRepository;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.order.service.CheckoutRules;
import com.buyology.ecommerce.role.domain.Role;
import com.buyology.ecommerce.role.domain.UserRole;
import com.buyology.ecommerce.role.domain.UserRoleId;
import com.buyology.ecommerce.role.repository.RoleRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * A distributor's team: invites, roles, approval limits and removal, for the company's owner and for
 * Dithari staff.
 *
 * <p>Every member is their own login: a user-type ADMIN account holding only the DISTRIBUTOR role, which
 * makes it privileged (two-factor sign-in, and a distributor-audience session only) while
 * JwtAuthenticationFilter grants it no staff authority. Like supplier approval, an email that already has
 * a login is refused rather than taken over: adding the role to a shopper's account would end their
 * storefront sign-in.
 */
@Service
public class DistributorTeamService {

    public static final String DISTRIBUTOR_ROLE = "DISTRIBUTOR";
    private static final SecureRandom RANDOM = new SecureRandom();
    /** At most one invite email per member per minute. */
    private static final Duration RESEND_COOLDOWN = Duration.ofMinutes(1);

    private final DistributorCompanyRepository companies;
    private final DistributorMemberRepository members;
    private final DistributorInviteTokenRepository tokens;
    private final UserRepository users;
    private final AuthCredentialRepository credentials;
    private final RefreshTokenRepository refreshTokens;
    private final RoleRepository roles;
    private final UserRoleRepository userRoles;
    private final DistributorMailer mailer;
    private final DistributorAudit audit;
    private final DistributorProperties props;

    public DistributorTeamService(DistributorCompanyRepository companies, DistributorMemberRepository members,
                                  DistributorInviteTokenRepository tokens, UserRepository users,
                                  AuthCredentialRepository credentials, RefreshTokenRepository refreshTokens,
                                  RoleRepository roles, UserRoleRepository userRoles, DistributorMailer mailer,
                                  DistributorAudit audit, DistributorProperties props) {
        this.companies = companies;
        this.members = members;
        this.tokens = tokens;
        this.users = users;
        this.credentials = credentials;
        this.refreshTokens = refreshTokens;
        this.roles = roles;
        this.userRoles = userRoles;
        this.mailer = mailer;
        this.audit = audit;
        this.props = props;
    }

    @Transactional(readOnly = true)
    public List<TeamMemberView> members(UUID companyId) {
        return members.findByCompanyIdOrderByCreatedAtAsc(companyId).stream().map(TeamMemberView::of).toList();
    }

    /** Invites a person to a company: their login, the DISTRIBUTOR role, the member row and the email. */
    @Transactional
    public TeamMemberView invite(UUID companyId, String rawName, String rawEmail, String rawRole, UUID invitedBy) {
        DistributorCompany company = companies.findById(companyId).orElseThrow(DistributorException::notFound);
        String name = rawName == null ? "" : rawName.trim();
        if (name.isEmpty() || name.length() > 160) throw DistributorException.invalid("name", "The name is required");
        String email = rawEmail == null ? "" : rawEmail.trim().toLowerCase(Locale.ROOT);
        if (!EmailValidation.isValid(email) || email.length() > 255) throw DistributorException.invalid("email", "The email is not valid");
        DistributorMember.Role role = DistributorMember.Role.fromApi(rawRole);
        if (role == null) throw DistributorException.invalid("role", "role must be owner, buyer, finance or logistics");

        DistributorMember existing = members.findByEmailIgnoreCase(email).orElse(null);
        if (existing != null) {
            if (!existing.getCompanyId().equals(companyId)) {
                throw DistributorException.conflict("email_taken", "This email already belongs to another account");
            }
            if (existing.getStatus() != DistributorMember.Status.DISABLED) {
                throw DistributorException.conflict("member_exists", "This person is already on the team");
            }
            // A removed member invited again: the same login, a fresh link.
            existing.setName(name);
            existing.setRole(role);
            existing.setStatus(existing.getJoinedAt() == null ? DistributorMember.Status.INVITED : DistributorMember.Status.ACTIVE);
            existing.setDisabledAt(null);
            if (existing.getStatus() == DistributorMember.Status.ACTIVE) {
                users.findById(existing.getUserId()).ifPresent(user -> {
                    user.setStatus("ACTIVE");
                    users.save(user);
                });
                members.save(existing);
                audit.success("DISTRIBUTOR_MEMBER_REINSTATE", DistributorAudit.MEMBER, existing.getId(), "role", role.api());
                return TeamMemberView.of(existing);
            }
            users.findById(existing.getUserId()).ifPresent(user -> {
                user.setStatus("ACTIVE");
                users.save(user);
            });
            sendInvite(existing, company, invitedBy);
            audit.success("DISTRIBUTOR_MEMBER_INVITE", DistributorAudit.MEMBER, existing.getId(), "role", role.api());
            return TeamMemberView.of(existing);
        }

        boolean loginExists = credentials.findAllByEmailIgnoreCase(email).stream()
                .anyMatch(c -> "LOCAL".equalsIgnoreCase(c.getProvider()));
        if (loginExists) {
            throw DistributorException.conflict("email_taken",
                    "This email already has a Dithari login; invite another address");
        }

        Users user = new Users();
        String[] parts = name.split("\\s+", 2);
        user.setFirstName(cut(parts[0], 100));
        user.setLastName(parts.length > 1 ? cut(parts[1], 100) : "");
        user.setUserType(Users.UserType.ADMIN);
        user.setIsGuest(false);
        user.setStatus("ACTIVE");
        users.save(user);

        AuthCredentials login = new AuthCredentials();
        login.setUserId(user.getId());
        login.setEmail(email);
        login.setProvider("LOCAL");
        login.setIsActive(true);
        login.setPhoneVerified(false);
        credentials.save(login);

        Role distributorRole = roles.findByName(DISTRIBUTOR_ROLE)
                .orElseThrow(() -> new IllegalStateException("The DISTRIBUTOR role is missing; RoleDataInitializer creates it at start-up"));
        UserRole userRole = new UserRole();
        userRole.setId(new UserRoleId(user.getId(), distributorRole.getId()));
        userRole.setUser(user);
        userRole.setRole(distributorRole);
        userRoles.save(userRole);

        DistributorMember member = new DistributorMember();
        member.setCompanyId(companyId);
        member.setUserId(user.getId());
        member.setEmail(email);
        member.setName(name);
        member.setRole(role);
        member.setStatus(DistributorMember.Status.INVITED);
        member.setInvitedBy(invitedBy);
        member.setInvitedAt(Instant.now());
        members.save(member);
        sendInvite(member, company, invitedBy);
        audit.success("DISTRIBUTOR_MEMBER_INVITE", DistributorAudit.MEMBER, member.getId(), "role", role.api());
        return TeamMemberView.of(member);
    }

    @Transactional
    public TeamMemberView resend(UUID companyId, UUID memberId, UUID actor) {
        DistributorMember member = member(companyId, memberId);
        if (member.getStatus() != DistributorMember.Status.INVITED) {
            throw DistributorException.conflict("not_invited", "This person has already joined");
        }
        if (member.getLastInviteSentAt() != null
                && member.getLastInviteSentAt().isAfter(Instant.now().minus(RESEND_COOLDOWN))) {
            throw new DistributorException(HttpStatus.TOO_MANY_REQUESTS, "invite_cooldown", "Wait a minute before sending it again");
        }
        DistributorCompany company = companies.findById(companyId).orElseThrow(DistributorException::notFound);
        sendInvite(member, company, actor);
        audit.success("DISTRIBUTOR_MEMBER_INVITE_RESEND", DistributorAudit.MEMBER, member.getId());
        return TeamMemberView.of(member);
    }

    @Transactional
    public void revokeInvite(UUID companyId, UUID memberId) {
        DistributorMember member = member(companyId, memberId);
        if (member.getStatus() != DistributorMember.Status.INVITED) {
            throw DistributorException.conflict("not_invited", "This person has already joined; remove them instead");
        }
        disable(member);
        audit.success("DISTRIBUTOR_MEMBER_INVITE_REVOKE", DistributorAudit.MEMBER, member.getId());
    }

    @Transactional
    public TeamMemberView changeRole(UUID companyId, UUID memberId, String rawRole) {
        DistributorMember member = member(companyId, memberId);
        DistributorMember.Role role = DistributorMember.Role.fromApi(rawRole);
        if (role == null) throw DistributorException.invalid("role", "role must be owner, buyer, finance or logistics");
        if (member.getRole() == DistributorMember.Role.OWNER && role != DistributorMember.Role.OWNER && isLastOwner(member)) {
            throw DistributorException.conflict("last_owner", "The company needs at least one owner");
        }
        String from = member.getRole().api();
        member.setRole(role);
        if (role != DistributorMember.Role.BUYER) member.setApprovalLimit(null);
        members.save(member);
        audit.success("DISTRIBUTOR_MEMBER_ROLE", DistributorAudit.MEMBER, member.getId(), "from", from, "to", role.api());
        return TeamMemberView.of(member);
    }

    @Transactional
    public TeamMemberView setApprovalLimit(UUID companyId, UUID memberId, BigDecimal limit) {
        DistributorMember member = member(companyId, memberId);
        if (member.getRole() != DistributorMember.Role.BUYER) {
            throw DistributorException.conflict("approval_limit_role", "Only buyers have an approval limit");
        }
        if (limit != null && (limit.signum() < 0 || limit.compareTo(CheckoutRules.MAX_APPROVAL_LIMIT) > 0 || !Money.hasCents(limit))) {
            throw DistributorException.badRequest("approval_limit_invalid", "The limit must be between 0 and 10,000,000");
        }
        member.setApprovalLimit(limit == null ? null : Money.of(limit));
        members.save(member);
        audit.success("DISTRIBUTOR_MEMBER_APPROVAL_LIMIT", DistributorAudit.MEMBER, member.getId(), "to", member.getApprovalLimit());
        return TeamMemberView.of(member);
    }

    /** Removes an active member: the login is suspended and every session of it ends. */
    @Transactional
    public void remove(UUID companyId, UUID memberId, UUID actingMemberId) {
        DistributorMember member = member(companyId, memberId);
        if (member.getId().equals(actingMemberId)) {
            throw DistributorException.conflict("cannot_remove_self", "You cannot remove yourself");
        }
        if (member.getRole() == DistributorMember.Role.OWNER && isLastOwner(member)) {
            throw DistributorException.conflict("last_owner", "The company needs at least one owner");
        }
        disable(member);
        audit.success("DISTRIBUTOR_MEMBER_REMOVE", DistributorAudit.MEMBER, member.getId(), "role", member.getRole().api());
    }

    /** Dithari staff turning a member back on. One who never joined gets a new invite. */
    @Transactional
    public TeamMemberView reactivate(UUID companyId, UUID memberId, UUID actor) {
        DistributorMember member = member(companyId, memberId);
        if (member.getStatus() != DistributorMember.Status.DISABLED) return TeamMemberView.of(member);
        member.setDisabledAt(null);
        users.findById(member.getUserId()).ifPresent(user -> {
            user.setStatus("ACTIVE");
            users.save(user);
        });
        if (member.getJoinedAt() == null) {
            member.setStatus(DistributorMember.Status.INVITED);
            sendInvite(member, companies.findById(companyId).orElseThrow(DistributorException::notFound), actor);
        } else {
            member.setStatus(DistributorMember.Status.ACTIVE);
            members.save(member);
        }
        audit.success("DISTRIBUTOR_MEMBER_REACTIVATE", DistributorAudit.MEMBER, member.getId());
        return TeamMemberView.of(member);
    }

    // ── helpers ──────────────────────────────────────────────────────────────────

    private DistributorMember member(UUID companyId, UUID memberId) {
        return members.findByIdAndCompanyId(memberId, companyId)
                .orElseThrow(() -> DistributorException.notFound("member_not_found", "Team member not found"));
    }

    private boolean isLastOwner(DistributorMember member) {
        return member.getStatus() == DistributorMember.Status.ACTIVE
                && members.countByCompanyIdAndRoleAndStatus(member.getCompanyId(), DistributorMember.Role.OWNER,
                DistributorMember.Status.ACTIVE) <= 1;
    }

    private void disable(DistributorMember member) {
        Instant now = Instant.now();
        member.setStatus(DistributorMember.Status.DISABLED);
        member.setDisabledAt(now);
        members.save(member);
        tokens.closeOpenTokens(member.getId(), now);
        users.findById(member.getUserId()).ifPresent(user -> {
            user.setStatus("SUSPENDED");
            users.save(user);
        });
        // Ends the access tokens already issued (their version no longer matches) and every refresh session.
        for (AuthCredentials login : credentials.findByUserId(member.getUserId())) {
            login.setTokenVersion(login.getTokenVersion() + 1);
            credentials.save(login);
            refreshTokens.revokeSessions(login, RefreshToken.RevokeReason.ADMIN_ACTION, now);
        }
    }

    /** A new single-use link (the old ones stop working) and the email that carries it. */
    private void sendInvite(DistributorMember member, DistributorCompany company, UUID actor) {
        Instant now = Instant.now();
        tokens.closeOpenTokens(member.getId(), now);
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        DistributorInviteToken token = new DistributorInviteToken();
        token.setMemberId(member.getId());
        token.setTokenHash(SecurityUtils.sha256Hex(raw));
        token.setExpiresAt(now.plus(Duration.ofHours(props.getInviteTtlHours())));
        tokens.save(token);
        member.setLastInviteSentAt(now);
        if (member.getInvitedAt() == null) member.setInvitedAt(now);
        if (actor != null && member.getInvitedBy() == null) member.setInvitedBy(actor);
        members.save(member);
        String link = props.getDashboardBaseUrl() + "/set-password?token=" + raw;
        mailer.invite(member.getEmail(), member.getName(), company.getName(), member.getRole().api(), link, props.getInviteTtlHours());
    }

    private static String cut(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
