package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.common.utils.SecurityUtils;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * The Dithari staff member calling an admin programme endpoint: their id for the record, their name where a
 * distributor sees it (a support reply), and a permission check for the one decision split between two
 * permissions (an MDF claim: approving pays, rejecting does not).
 */
@Component
public class StaffCaller {

    /** How Dithari appears in lead and sell-out histories ("dithari" in the other areas, as the dashboard does). */
    public static final String DITHARI = "Dithari";
    public static final String DITHARI_LOWER = "dithari";

    private final UserRepository users;

    public StaffCaller(UserRepository users) {
        this.users = users;
    }

    public UUID userId() {
        return SecurityUtils.currentUserIdOrNull();
    }

    /** "First Last" of the signed-in staff member, or "Dithari" when the account has no name. */
    public String displayName() {
        UUID id = userId();
        if (id == null) return DITHARI;
        return users.findById(id).map(StaffCaller::nameOf).orElse(DITHARI);
    }

    public static String nameOf(Users user) {
        String first = user.getFirstName() == null ? "" : user.getFirstName().trim();
        String last = user.getLastName() == null ? "" : user.getLastName().trim();
        String name = (first + " " + last).trim();
        return name.isEmpty() ? DITHARI : name.length() > 160 ? name.substring(0, 160) : name;
    }

    /** SUPERADMIN, or the caller holds {@code authority}. */
    public boolean has(String authority) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) return false;
        return auth.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority())
                || "ROLE_SUPERADMIN".equals(a.getAuthority()));
    }
}
