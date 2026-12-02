package com.buyology.ecommerce.distributor.order.domain;

/** card = Stripe; bank_transfer = a transfer with proof, reviewed by Dithari; account = on credit terms. */
public enum DistributorPaymentMethod {
    CARD, BANK_TRANSFER, ACCOUNT;

    public String api() { return name().toLowerCase(); }

    public static DistributorPaymentMethod fromApi(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
