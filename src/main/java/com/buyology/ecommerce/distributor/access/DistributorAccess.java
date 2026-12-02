package com.buyology.ecommerce.distributor.access;

import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.company.repository.DistributorMemberRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Who is calling a distributor endpoint, and whether their role allows it.
 *
 * <p>Read from the database on every call rather than from token claims, like the staff permissions
 * in JwtAuthenticationFilter: a member who is disabled, or whose company is suspended, loses access on
 * the next request, not when their token expires. Staff accounts are not members and are refused here
 * even though their token is valid.
 */
@Component("distributorAccess")
public class DistributorAccess {

    private static final String DISTRIBUTOR_AUTHORITY = "ROLE_DISTRIBUTOR";

    private final DistributorMemberRepository members;
    private final DistributorCompanyRepository companies;

    public DistributorAccess(DistributorMemberRepository members, DistributorCompanyRepository companies) {
        this.members = members;
        this.companies = companies;
    }

    /** The calling member, or 403. */
    public DistributorPrincipal current() {
        UUID userId = SecurityUtils.currentUserIdOrNull();
        if (userId == null || !hasDistributorRole()) {
            throw DistributorException.forbidden();
        }
        DistributorMember member = members.findByUserId(userId).orElseThrow(DistributorException::forbidden);
        if (member.getStatus() != DistributorMember.Status.ACTIVE) {
            throw new DistributorException(HttpStatus.FORBIDDEN, "member_disabled",
                    "This team member account is not active.");
        }
        DistributorCompany company = companies.findById(member.getCompanyId())
                .orElseThrow(DistributorException::forbidden);
        if (!company.isActive()) {
            throw new DistributorException(HttpStatus.FORBIDDEN, "company_suspended",
                    "Your company's distributor account is suspended. Please contact Dithari.");
        }
        return new DistributorPrincipal(userId, member.getId(), company.getId(), member.getRole(),
                member.getName(), member.getApprovalLimit());
    }

    /** The calling member, if their role allows {@code action}; otherwise 403 {@code forbidden}. */
    public DistributorPrincipal require(DistributorAction action) {
        DistributorPrincipal principal = current();
        if (!principal.can(action)) {
            throw DistributorException.forbidden();
        }
        return principal;
    }

    /** The calling member, if their role allows any of {@code actions}. */
    public DistributorPrincipal requireAny(DistributorAction... actions) {
        DistributorPrincipal principal = current();
        for (DistributorAction action : actions) {
            if (principal.can(action)) return principal;
        }
        throw DistributorException.forbidden();
    }

    private static boolean hasDistributorRole() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> DISTRIBUTOR_AUTHORITY.equals(a.getAuthority()));
    }
}
