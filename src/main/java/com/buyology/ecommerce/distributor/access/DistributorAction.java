package com.buyology.ecommerce.distributor.access;

import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role.BUYER;
import static com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role.FINANCE;
import static com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role.LOGISTICS;
import static com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role.OWNER;

/**
 * What a distributor role may do: the distributor dashboard's {@code src/lib/account/permissions.ts},
 * enforced here so hiding a button in the dashboard is never the only thing that stops a request.
 * Keep the two in step. {@link #STORE_VIEW} and {@link #STORE_MANAGE} are backend additions for the
 * "My store" pages.
 */
public enum DistributorAction {

    CATALOG_VIEW("catalog.view", OWNER, BUYER, FINANCE, LOGISTICS),
    CART_USE("cart.use", OWNER, BUYER),
    CHECKOUT("checkout", OWNER, BUYER),
    QUOTES_MANAGE("quotes.manage", OWNER, BUYER),
    ORDERS_VIEW("orders.view", OWNER, BUYER, FINANCE, LOGISTICS),
    ORDERS_REORDER("orders.reorder", OWNER, BUYER),
    ORDERS_APPROVE("orders.approve", OWNER, FINANCE),
    SAVED_CARTS_MANAGE("savedCarts.manage", OWNER, BUYER),
    BULK_ORDER_USE("bulkOrder.use", OWNER, BUYER),
    ALLOCATIONS_VIEW("allocations.view", OWNER, BUYER, LOGISTICS),
    SHIPMENTS_VIEW("shipments.view", OWNER, BUYER, FINANCE, LOGISTICS),
    WAREHOUSES_MANAGE("warehouses.manage", OWNER, LOGISTICS),
    WARRANTY_VIEW("warranty.view", OWNER, BUYER, FINANCE, LOGISTICS),
    RETURNS_MANAGE("returns.manage", OWNER, BUYER, LOGISTICS),
    MARKETING_USE("marketing.use", OWNER, BUYER),
    PRICE_LIST_VIEW("priceList.view", OWNER, BUYER, FINANCE),
    INVOICES_VIEW("invoices.view", OWNER, BUYER, FINANCE),
    INVOICES_PAY("invoices.pay", OWNER, FINANCE),
    PAYMENTS_VIEW("payments.view", OWNER, FINANCE),
    STATEMENTS_VIEW("statements.view", OWNER, FINANCE),
    CREDIT_VIEW("credit.view", OWNER, FINANCE),
    CREDIT_REQUEST_INCREASE("credit.requestIncrease", OWNER),
    RESELLERS_VIEW("resellers.view", OWNER, BUYER),
    RESELLERS_MANAGE("resellers.manage", OWNER),
    LEADS_MANAGE("leads.manage", OWNER, BUYER),
    SELL_OUT_SUBMIT("sellOut.submit", OWNER, BUYER, LOGISTICS),
    TARGETS_VIEW("targets.view", OWNER, BUYER, FINANCE),
    MDF_MANAGE("mdf.manage", OWNER, BUYER),
    AGREEMENT_VIEW("agreement.view", OWNER, FINANCE),
    DOCUMENTS_MANAGE("documents.manage", OWNER),
    SUPPORT_USE("support.use", OWNER, BUYER, FINANCE, LOGISTICS),
    TEAM_MANAGE("team.manage", OWNER),
    NOTIFICATIONS_VIEW("notifications.view", OWNER, BUYER, FINANCE, LOGISTICS),
    VERIFICATION_VIEW("verification.view", OWNER, BUYER, FINANCE, LOGISTICS),
    APPLICATION_EDIT("application.edit", OWNER),
    PROFILE_VIEW("profile.view", OWNER, BUYER, FINANCE, LOGISTICS),
    /** Backend addition: see the region store's listings that came from this company's deliveries. */
    STORE_VIEW("store.view", OWNER, BUYER, FINANCE, LOGISTICS),
    /** Backend addition: set a listing's retail price and switch it on or off. */
    STORE_MANAGE("store.manage", OWNER, BUYER),
    /** Backend addition (checkpoint 2): see the retail orders of the region store. */
    STORE_ORDERS_VIEW("storeOrders.view", OWNER, BUYER, FINANCE, LOGISTICS),
    /** Backend addition (checkpoint 2): move those orders through packing and delivery. */
    STORE_ORDERS_FULFIL("storeOrders.fulfil", OWNER, LOGISTICS),
    /**
     * Backend addition (checkpoint 2): upload bank-transfer proofs and submit transfers. Owner and finance
     * always; buyers too when DISTRIBUTOR_BUYER_CAN_SUBMIT_PROOF is on (granted by the policy, not here).
     */
    BANK_TRANSFERS_SUBMIT("bankTransfers.submit", OWNER, FINANCE);

    private final String api;
    private final Set<Role> roles;

    DistributorAction(String api, Role... roles) {
        this.api = api;
        this.roles = EnumSet.copyOf(Arrays.asList(roles));
    }

    public String api() { return api; }

    public boolean allows(Role role) {
        return role != null && roles.contains(role);
    }

    /** Every action a role may take, in the dashboard's spelling. */
    public static List<String> allowedFor(Role role) {
        return Arrays.stream(values()).filter(a -> a.allows(role)).map(DistributorAction::api).toList();
    }
}
