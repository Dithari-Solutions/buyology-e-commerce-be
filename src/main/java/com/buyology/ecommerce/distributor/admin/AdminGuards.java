package com.buyology.ecommerce.distributor.admin;

/**
 * The {@code @PreAuthorize} expressions of the admin distributor endpoints: SUPERADMIN, or the area's
 * permission. Reads also accept {@code distributor:view}. There is deliberately no legacyAdmin()
 * fallback: distributor money and stock are opened to staff role by role in Roles & Permissions.
 */
public final class AdminGuards {

    private static final String SUPER = "hasRole('SUPERADMIN')";

    public static final String VIEW_COMPANIES = SUPER + " or hasAuthority('distributor:view') or hasAuthority('distributor:manage')";
    public static final String MANAGE_COMPANIES = SUPER + " or hasAuthority('distributor:manage')";
    public static final String VIEW_CATALOG = SUPER + " or hasAuthority('distributor:view') or hasAuthority('distributor:catalog')";
    public static final String MANAGE_CATALOG = SUPER + " or hasAuthority('distributor:catalog')";
    public static final String VIEW_ORDERS = SUPER + " or hasAuthority('distributor:view') or hasAuthority('distributor:orders')";
    public static final String MANAGE_ORDERS = SUPER + " or hasAuthority('distributor:orders')";
    public static final String VIEW_PAYMENTS = SUPER + " or hasAuthority('distributor:view') or hasAuthority('distributor:payments')";
    public static final String MANAGE_PAYMENTS = SUPER + " or hasAuthority('distributor:payments')";

    private AdminGuards() {
    }
}
