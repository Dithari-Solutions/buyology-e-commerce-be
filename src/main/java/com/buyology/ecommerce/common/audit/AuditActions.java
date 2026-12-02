package com.buyology.ecommerce.common.audit;

/**
 * Action codes for changes to who can do what on the dashboard. Sentinel reads them from the monitor
 * feed, so a renamed code is a missed alert: treat these strings as part of that contract.
 *
 * <p>Unless noted, the entity is the target account: entityType {@link #USERS}, entityId its user id.
 */
public final class AuditActions {

    public static final String USERS = "Users";
    public static final String ROLES = "Roles";

    /** Sign-in. On a failure the entity id is the email that was typed, so the feed hashes it. */
    public static final String AUTH_LOGIN = "AUTH_LOGIN";

    /** A dashboard account came into being: created, promoted from a customer, or signed up by a superadmin. */
    public static final String ADMIN_CREATE = "ADMIN_CREATE";
    /** A role granted to an existing account. details.role is the role. */
    public static final String ADMIN_ROLE_ASSIGN = "ADMIN_ROLE_ASSIGN";
    /** A role taken from an account. details.role is the role. */
    public static final String ADMIN_ROLE_REMOVE = "ADMIN_ROLE_REMOVE";
    /** A per-account permission override added (details.to = ALLOW or DENY) or removed (details.from). */
    public static final String ADMIN_PERMISSION_CHANGE = "ADMIN_PERMISSION_CHANGE";
    /** A privileged account blocked: it can no longer sign in and its sessions are over. */
    public static final String ADMIN_DEACTIVATE = "ADMIN_DEACTIVATE";
    /** A blocked privileged account let back in. */
    public static final String ADMIN_REACTIVATE = "ADMIN_REACTIVATE";
    /** A dashboard account deleted (anonymised; its roles and overrides dropped). */
    public static final String ADMIN_DELETE = "ADMIN_DELETE";
    /**
     * A role's own permissions changed, which changes every holder at once. entityType {@link #ROLES},
     * entityId the role id; details.permission lists the change as {@code +code} and {@code -code},
     * details.count is how many accounts hold the role.
     */
    public static final String ROLE_PERMISSION_CHANGE = "ROLE_PERMISSION_CHANGE";
    /**
     * A privileged account signed in without its authenticator code, as a listed service account that
     * presented the exempt key (see {@code MfaExemptions}). Expected for the n8n workflow and nobody else.
     */
    public static final String MFA_EXEMPT_SIGNIN = "MFA_EXEMPT_SIGNIN";

    private AuditActions() {
    }
}
