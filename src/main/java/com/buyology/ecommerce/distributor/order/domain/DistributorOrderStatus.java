package com.buyology.ecommerce.distributor.order.domain;

import java.util.EnumSet;
import java.util.Set;

/**
 * awaiting_payment (card or bank transfer not yet received) → placed → processing → shipped → delivered,
 * or cancelled before shipping. Dithari moves the order; payments release awaiting_payment.
 */
public enum DistributorOrderStatus {
    AWAITING_PAYMENT, PLACED, PROCESSING, SHIPPED, DELIVERED, CANCELLED;

    /** Orders whose units are held against the ERPNext stock: not yet shipped and not cancelled. */
    public static final Set<DistributorOrderStatus> RESERVING = EnumSet.of(AWAITING_PAYMENT, PLACED, PROCESSING);

    public String api() { return name().toLowerCase(); }

    public boolean isFinal() { return this == DELIVERED || this == CANCELLED; }

    public static DistributorOrderStatus fromApi(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
