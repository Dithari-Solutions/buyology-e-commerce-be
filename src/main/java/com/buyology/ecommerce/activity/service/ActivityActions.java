package com.buyology.ecommerce.activity.service;

import com.buyology.ecommerce.common.audit.AuditActions;

import java.util.Set;

/**
 * What an activity entry says was done, and to what kind of item. The dashboard has words for each
 * code ({@code src/activity/activityText.ts}); an unknown code still shows, in words, so a new one is
 * safe to add. Never rename one: saved filters and old rows use it.
 */
public final class ActivityActions {

    // ── Kinds of item ─────────────────────────────────────────────────────────
    public static final String ORDER = "ORDER";
    public static final String PRODUCT = "PRODUCT";
    public static final String STORE = "STORE";
    /** A staff account; the same value audit_events uses. */
    public static final String USERS = AuditActions.USERS;
    public static final String ROLES = AuditActions.ROLES;

    // ── Orders ────────────────────────────────────────────────────────────────
    public static final String ORDER_STATUS_CHANGE = "ORDER_STATUS_CHANGE";
    public static final String ORDER_COURIER_ASSIGN = "ORDER_COURIER_ASSIGN";
    public static final String ORDER_PAYMENT_VERIFY = "ORDER_PAYMENT_VERIFY";
    public static final String ORDER_CASH_COLLECTED = "ORDER_CASH_COLLECTED";
    public static final String ORDER_EDIT = "ORDER_EDIT";
    public static final String ORDER_REFUND = "ORDER_REFUND";
    public static final String ORDER_TRASH = "ORDER_TRASH";
    public static final String ORDER_RESTORE = "ORDER_RESTORE";

    // ── Products ──────────────────────────────────────────────────────────────
    public static final String PRODUCT_CREATE = "PRODUCT_CREATE";
    public static final String PRODUCT_UPDATE = "PRODUCT_UPDATE";
    public static final String PRODUCT_STATUS_CHANGE = "PRODUCT_STATUS_CHANGE";
    public static final String PRODUCT_PRICE_CHANGE = "PRODUCT_PRICE_CHANGE";
    public static final String PRODUCT_STOCK_CHANGE = "PRODUCT_STOCK_CHANGE";
    public static final String PRODUCT_TRASH = "PRODUCT_TRASH";
    public static final String PRODUCT_RESTORE = "PRODUCT_RESTORE";
    public static final String PRODUCT_DELETE = "PRODUCT_DELETE";

    // ── Stores ────────────────────────────────────────────────────────────────
    public static final String STORE_CREATE = "STORE_CREATE";
    public static final String STORE_UPDATE = "STORE_UPDATE";
    public static final String STORE_STATUS_CHANGE = "STORE_STATUS_CHANGE";
    public static final String STORE_ADMIN_ADD = "STORE_ADMIN_ADD";
    public static final String STORE_ADMIN_REMOVE = "STORE_ADMIN_REMOVE";
    public static final String STORE_LOCATION_CHANGE = "STORE_LOCATION_CHANGE";
    public static final String STORE_PRODUCT_ASSIGN = "STORE_PRODUCT_ASSIGN";
    public static final String STORE_PRODUCT_REMOVE = "STORE_PRODUCT_REMOVE";

    /** Staff account and role changes, recorded in audit_events and copied here. */
    public static final Set<String> FROM_AUDIT = Set.of(
            AuditActions.ADMIN_CREATE,
            AuditActions.ADMIN_ROLE_ASSIGN,
            AuditActions.ADMIN_ROLE_REMOVE,
            AuditActions.ADMIN_PERMISSION_CHANGE,
            AuditActions.ADMIN_DEACTIVATE,
            AuditActions.ADMIN_REACTIVATE,
            AuditActions.ADMIN_DELETE,
            AuditActions.ROLE_PERMISSION_CHANGE);

    private ActivityActions() {
    }
}
