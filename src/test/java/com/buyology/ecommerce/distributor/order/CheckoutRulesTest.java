package com.buyology.ecommerce.distributor.order;

import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import com.buyology.ecommerce.distributor.order.service.CheckoutRules;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** The approval threshold and the requested-date rule, as the dashboard's mock applies them. */
class CheckoutRulesTest {

    @Test
    void aBuyerAboveTheirLimitNeedsApproval() {
        assertThat(CheckoutRules.needsApproval(Role.BUYER, new BigDecimal("5000"), new BigDecimal("5000.01"))).isTrue();
    }

    @Test
    void exactlyTheLimitDoesNot() {
        assertThat(CheckoutRules.needsApproval(Role.BUYER, new BigDecimal("5000"), new BigDecimal("5000.00"))).isFalse();
    }

    @Test
    void noLimitMeansNoApproval() {
        assertThat(CheckoutRules.needsApproval(Role.BUYER, null, new BigDecimal("999999"))).isFalse();
    }

    @Test
    void onlyBuyersAreLimited() {
        for (Role role : new Role[]{Role.OWNER, Role.FINANCE, Role.LOGISTICS}) {
            assertThat(CheckoutRules.needsApproval(role, new BigDecimal("1"), new BigDecimal("100"))).as(role.name()).isFalse();
        }
    }

    @Test
    void aZeroLimitSendsEveryPaidOrderForApproval() {
        assertThat(CheckoutRules.needsApproval(Role.BUYER, BigDecimal.ZERO, new BigDecimal("0.01"))).isTrue();
    }

    @Test
    void requestedDatesNeedTwoBusinessDays() {
        LocalDate friday = LocalDate.parse("2026-11-27");
        // Friday + 2 business days = Tuesday.
        assertThat(CheckoutRules.addBusinessDays(friday, 2)).isEqualTo(LocalDate.parse("2026-12-01"));
        assertThat(CheckoutRules.requestedDateProblem("2026-11-30", friday)).isEqualTo("too_soon");
        assertThat(CheckoutRules.requestedDateProblem("2026-12-01", friday)).isNull();
        assertThat(CheckoutRules.requestedDateProblem("2027-06-01", friday)).isEqualTo("too_late");
        assertThat(CheckoutRules.requestedDateProblem("2026-13-01", friday)).isEqualTo("invalid");
        assertThat(CheckoutRules.requestedDateProblem("tomorrow", friday)).isEqualTo("invalid");
    }
}
