package com.buyology.ecommerce.distributor.order.domain;

/** The dashboard's delivery options for distributor orders; "pickup" is collection from Dithari. */
public enum DeliveryOption {
    STANDARD(3, 5), EXPRESS(1, 2), FREIGHT(4, 7), PICKUP(1, 1);

    private final int minDays;
    private final int maxDays;

    DeliveryOption(int minDays, int maxDays) {
        this.minDays = minDays;
        this.maxDays = maxDays;
    }

    public int minDays() { return minDays; }
    public int maxDays() { return maxDays; }

    public String api() { return name().toLowerCase(); }

    public boolean isCollection() { return this == PICKUP; }

    public static DeliveryOption fromApi(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
