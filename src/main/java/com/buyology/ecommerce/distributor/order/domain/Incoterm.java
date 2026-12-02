package com.buyology.ecommerce.distributor.order.domain;

/** Incoterms 2020 offered to distributors. DAP is the dashboard's default. */
public enum Incoterm {
    EXW, FCA, DAP, DDP;

    public static Incoterm fromApi(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
