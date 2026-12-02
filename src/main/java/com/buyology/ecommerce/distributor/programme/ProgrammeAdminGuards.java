package com.buyology.ecommerce.distributor.programme;

/**
 * The {@code @PreAuthorize} expressions of the programme's admin endpoints: SUPERADMIN, or the area's permission;
 * reads also accept {@code distributor:view}. Like checkpoint 1's AdminGuards there is no legacy-admin fallback.
 * Paying money out (settling a rebate, approving an MDF claim) needs {@code distributor:payments}, the permission
 * that already approves bank transfers, so a programme manager alone cannot credit an account.
 */
public final class ProgrammeAdminGuards {

    public static final String PROGRAMME = "distributor:programme";
    public static final String SUPPORT = "distributor:support";
    public static final String PAYMENTS = "distributor:payments";

    private static final String SUPER = "hasRole('SUPERADMIN')";

    public static final String VIEW = SUPER + " or hasAuthority('distributor:view') or hasAuthority('" + PROGRAMME + "')";
    public static final String MANAGE = SUPER + " or hasAuthority('" + PROGRAMME + "')";
    public static final String SETTLE = SUPER + " or hasAuthority('" + PAYMENTS + "')";
    /** An MDF claim decision: approving pays (payments), rejecting does not (programme); the service tells them apart. */
    public static final String DECIDE_CLAIM = SUPER + " or hasAuthority('" + PROGRAMME + "') or hasAuthority('" + PAYMENTS + "')";
    public static final String VIEW_SUPPORT = SUPER + " or hasAuthority('distributor:view') or hasAuthority('" + SUPPORT + "')";
    public static final String MANAGE_SUPPORT = SUPER + " or hasAuthority('" + SUPPORT + "')";
    public static final String UPLOAD = SUPER + " or hasAuthority('" + PROGRAMME + "') or hasAuthority('" + SUPPORT + "')";

    private ProgrammeAdminGuards() {
    }
}
