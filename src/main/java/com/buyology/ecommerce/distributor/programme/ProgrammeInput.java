package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.Money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The input checks every programme area runs (the dashboard's zod schemas, repeated on the server). Each failure
 * is {@code invalid_input} with the field named, unless the area has its own code.
 */
public final class ProgrammeInput {

    public static final Pattern PHONE = Pattern.compile("^\\+?[0-9][0-9 ()-]{6,19}$");
    public static final Pattern EMAIL = Pattern.compile("^[^\\s@<>\"]+@[^\\s@<>\"]+\\.[^\\s@<>\"]+$");

    private ProgrammeInput() {
    }

    /** Trimmed text of {@code min}–{@code max} characters. */
    public static String text(String value, int min, int max, String field) {
        String v = value == null ? "" : value.trim();
        if (v.length() < min || v.length() > max) {
            throw DistributorException.invalid(field, field + " must be " + min + " to " + max + " characters");
        }
        return v;
    }

    /** Trimmed text of at most {@code max} characters, or null when blank. */
    public static String optional(String value, int max, String field) {
        if (value == null || value.isBlank()) return null;
        String v = value.trim();
        if (v.length() > max) throw DistributorException.invalid(field, field + " must be at most " + max + " characters");
        return v;
    }

    public static String email(String value, String field) {
        String v = value == null ? "" : value.trim();
        if (v.isEmpty() || v.length() > 160 || !EMAIL.matcher(v).matches()) {
            throw DistributorException.invalid(field, "Enter a valid email address");
        }
        return v;
    }

    public static String phone(String value, String field) {
        String v = value == null ? "" : value.trim();
        if (!PHONE.matcher(v).matches()) throw DistributorException.invalid(field, "Enter a valid phone number");
        return v;
    }

    /** A positive amount with at most two decimals, up to {@link Money#MAX_AMOUNT}. */
    public static BigDecimal money(BigDecimal value, String field) {
        if (value == null || value.signum() <= 0 || value.compareTo(Money.MAX_AMOUNT) > 0 || !Money.hasCents(value)) {
            throw DistributorException.invalid(field, "Enter an amount above 0 with at most two decimals");
        }
        return Money.of(value);
    }

    /** A YYYY-MM-DD date, or {@code invalid_input}. */
    public static LocalDate date(String value, String field) {
        if (value == null || value.isBlank()) throw DistributorException.invalid(field, "Enter a date");
        try {
            return LocalDate.parse(value.trim());
        } catch (DateTimeParseException e) {
            throw DistributorException.invalid(field, "Use the date format YYYY-MM-DD");
        }
    }

    /**
     * A percent or rate without trailing zeros, but never in exponent form: 10.00 becomes 10, not 1E+1, which
     * Jackson would write into the JSON as it is.
     */
    public static BigDecimal plain(BigDecimal value) {
        if (value == null) return null;
        BigDecimal stripped = value.stripTrailingZeros();
        return stripped.scale() < 0 ? stripped.setScale(0) : stripped;
    }

    /** A UUID from text, or null when it is not one. */
    public static UUID uuid(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
