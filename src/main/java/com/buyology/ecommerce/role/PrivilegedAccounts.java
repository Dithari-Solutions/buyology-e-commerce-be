package com.buyology.ecommerce.role;

import com.buyology.ecommerce.user.domain.Users;

import java.util.Collection;

/**
 * Which accounts count as privileged, in one place.
 *
 * <p>Sign-in and the JWT filter each kept their own list and they had drifted apart: the filter refused
 * PROCUREMENT and REPAIR tokens outside the dashboard while sign-in did not ask those accounts for a
 * second factor at all.
 *
 * <p>Privileged means a staff account (user type ADMIN) or any account holding a role. Every role there
 * is belongs to staff or a supplier (customers hold none), so a role is what grants dashboard powers. The
 * list used to name six roles, which left a customer-type account holding COURIER_ADMIN (every order),
 * MARKETING or STORE_ADMIN with those powers, no second factor and storefront sign-in. Counting every
 * role also covers a role added later without anyone remembering this list.
 */
public final class PrivilegedAccounts {

    private static final String SUPPLIER = "SUPPLIER";
    private static final String DISTRIBUTOR = "DISTRIBUTOR";

    private PrivilegedAccounts() {
    }

    /** Privileged accounts may only use the dashboard, and are gated by two-factor sign-in. */
    public static boolean isPrivileged(Users.UserType userType, Collection<String> roleNames) {
        return userType == Users.UserType.ADMIN
                || (roleNames != null && roleNames.stream().anyMatch(name -> name != null && !name.isBlank()));
    }

    /**
     * An approved supplier with no staff role alongside. Supplier approval creates a user-type ADMIN
     * account, but a supplier is an outside company, so that user type must not mean admin access.
     */
    public static boolean isSupplierOnly(Collection<String> roleNames) {
        return !roleNames.isEmpty() && roleNames.stream().allMatch(SUPPLIER::equalsIgnoreCase);
    }

    /**
     * A distributor team member and nothing else. The account is user-type ADMIN like a supplier's, but
     * it belongs to an outside company: it gets no staff authority, and its sessions use the
     * "distributor" audience, from the distributor dashboard's origin only, never "dashboard".
     */
    public static boolean isDistributorOnly(Collection<String> roleNames) {
        return roleNames != null && !roleNames.isEmpty() && roleNames.stream().allMatch(DISTRIBUTOR::equalsIgnoreCase);
    }
}
