package com.buyology.ecommerce.distributor.access;

import com.buyology.ecommerce.distributor.company.domain.DistributorMember;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * The signed-in distributor member, resolved from the database on every request. {@link #companyId()}
 * scopes every query a distributor endpoint makes.
 */
public record DistributorPrincipal(
        UUID userId,
        UUID memberId,
        UUID companyId,
        DistributorMember.Role role,
        String name,
        BigDecimal approvalLimit) {

    public boolean can(DistributorAction action) {
        return action.allows(role);
    }
}
