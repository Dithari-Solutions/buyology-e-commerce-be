package com.buyology.ecommerce.distributor.common;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Two-decimal money, rounded half up, as every distributor amount is stored and shown. */
public final class Money {

    public static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    /** The largest single amount a distributor may send or be charged. */
    public static final BigDecimal MAX_AMOUNT = new BigDecimal("10000000.00");

    private Money() {
    }

    public static BigDecimal of(BigDecimal value) {
        return value == null ? ZERO : value.setScale(2, RoundingMode.HALF_UP);
    }

    public static BigDecimal of(String value) {
        return of(new BigDecimal(value));
    }

    public static BigDecimal times(BigDecimal unit, int quantity) {
        return of(of(unit).multiply(BigDecimal.valueOf(quantity)));
    }

    public static boolean positive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }

    /** True when the value has no more than two decimals (12.30 yes, 12.305 no). */
    public static boolean hasCents(BigDecimal value) {
        return value != null && value.stripTrailingZeros().scale() <= 2;
    }

    /** {@code percent}% of {@code base}, e.g. VAT. */
    public static BigDecimal percentOf(BigDecimal base, BigDecimal percent) {
        if (base == null || percent == null) return ZERO;
        return of(base.multiply(percent).divide(HUNDRED, 6, RoundingMode.HALF_UP));
    }

    /** A percent as the fraction the dashboard shows: 5 becomes 0.05. */
    public static BigDecimal fraction(BigDecimal percent) {
        if (percent == null) return BigDecimal.ZERO;
        return percent.divide(HUNDRED, 4, RoundingMode.HALF_UP).stripTrailingZeros();
    }

    public static BigDecimal min(BigDecimal a, BigDecimal b) {
        return a.compareTo(b) <= 0 ? a : b;
    }

    public static BigDecimal max(BigDecimal a, BigDecimal b) {
        return a.compareTo(b) >= 0 ? a : b;
    }

    /** The amount in the currency's smallest unit, as Stripe expects (cents for USD). */
    public static long toMinor(BigDecimal amount, String currency) {
        BigDecimal value = of(amount);
        if (isZeroDecimal(currency)) {
            return value.setScale(0, RoundingMode.HALF_UP).longValueExact();
        }
        return value.multiply(HUNDRED).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    /** Stripe's zero-decimal currencies that could plausibly be used here. */
    private static boolean isZeroDecimal(String currency) {
        if (currency == null) return false;
        return switch (currency.toUpperCase()) {
            case "JPY", "KRW", "VND", "CLP", "PYG", "UGX", "XAF", "XOF", "RWF", "KMF", "GNF", "MGA", "VUV", "XPF", "BIF", "DJF" -> true;
            default -> false;
        };
    }
}
