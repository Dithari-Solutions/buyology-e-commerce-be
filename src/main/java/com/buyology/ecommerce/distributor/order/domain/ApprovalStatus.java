package com.buyology.ecommerce.distributor.order.domain;

public enum ApprovalStatus {
    PENDING, APPROVED, REJECTED;

    public String api() { return name().toLowerCase(); }

    public static ApprovalStatus fromApi(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
