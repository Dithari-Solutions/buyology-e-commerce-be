package com.buyology.ecommerce.distributor.access;

import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The server's copy of the dashboard's role matrix (src/lib/account/permissions.ts). A drift here is a
 * button the dashboard shows that the API refuses, or worse, an action the API allows that the dashboard
 * meant to hide.
 */
class DistributorActionTest {

    @Test
    void ownerCanDoEverything() {
        for (DistributorAction action : DistributorAction.values()) {
            assertThat(action.allows(Role.OWNER)).as(action.api()).isTrue();
        }
    }

    @Test
    void buyingIsOwnerAndBuyer() {
        assertThat(DistributorAction.CHECKOUT.allows(Role.BUYER)).isTrue();
        assertThat(DistributorAction.CHECKOUT.allows(Role.FINANCE)).isFalse();
        assertThat(DistributorAction.CHECKOUT.allows(Role.LOGISTICS)).isFalse();
    }

    @Test
    void approvingIsOwnerAndFinanceOnly() {
        assertThat(DistributorAction.ORDERS_APPROVE.allows(Role.FINANCE)).isTrue();
        assertThat(DistributorAction.ORDERS_APPROVE.allows(Role.BUYER)).isFalse();
        assertThat(DistributorAction.ORDERS_APPROVE.allows(Role.LOGISTICS)).isFalse();
    }

    @Test
    void moneyIsOwnerAndFinance() {
        for (DistributorAction action : List.of(DistributorAction.INVOICES_PAY, DistributorAction.PAYMENTS_VIEW,
                DistributorAction.STATEMENTS_VIEW, DistributorAction.CREDIT_VIEW)) {
            assertThat(action.allows(Role.FINANCE)).as(action.api()).isTrue();
            assertThat(action.allows(Role.BUYER)).as(action.api()).isFalse();
            assertThat(action.allows(Role.LOGISTICS)).as(action.api()).isFalse();
        }
        // Buyers see invoices (their orders' paperwork) but do not pay them.
        assertThat(DistributorAction.INVOICES_VIEW.allows(Role.BUYER)).isTrue();
        assertThat(DistributorAction.INVOICES_VIEW.allows(Role.LOGISTICS)).isFalse();
    }

    @Test
    void warehousesAreOwnerAndLogistics() {
        assertThat(DistributorAction.WAREHOUSES_MANAGE.allows(Role.LOGISTICS)).isTrue();
        assertThat(DistributorAction.WAREHOUSES_MANAGE.allows(Role.BUYER)).isFalse();
        assertThat(DistributorAction.WAREHOUSES_MANAGE.allows(Role.FINANCE)).isFalse();
    }

    @Test
    void theTeamIsTheOwners() {
        for (Role role : List.of(Role.BUYER, Role.FINANCE, Role.LOGISTICS)) {
            assertThat(DistributorAction.TEAM_MANAGE.allows(role)).isFalse();
        }
    }

    @Test
    void storePricesAreOwnerAndBuyerButEveryoneSeesTheStore() {
        assertThat(DistributorAction.STORE_MANAGE.allows(Role.BUYER)).isTrue();
        assertThat(DistributorAction.STORE_MANAGE.allows(Role.FINANCE)).isFalse();
        assertThat(DistributorAction.STORE_VIEW.allows(Role.LOGISTICS)).isTrue();
    }

    @Test
    void theSessionListsActionsInTheDashboardsSpelling() {
        assertThat(DistributorAction.allowedFor(Role.LOGISTICS))
                .contains("shipments.view", "warehouses.manage", "orders.view")
                .doesNotContain("checkout", "invoices.pay", "team.manage");
        assertThat(DistributorAction.allowedFor(null)).isEmpty();
    }
}
