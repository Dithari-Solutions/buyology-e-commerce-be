package com.buyology.ecommerce.distributor.order.service;

import com.buyology.ecommerce.distributor.company.domain.DistributorMember;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/** The checkout rules the dashboard's mock applies, here so the server applies the same ones. */
public final class CheckoutRules {

    /** Lead time for a requested delivery date, in business days (Monday to Friday, as in the UAE). */
    public static final int MIN_REQUESTED_LEAD_DAYS = 2;
    /** Furthest a delivery can be requested ahead, in calendar days. */
    public static final int MAX_REQUESTED_AHEAD_DAYS = 180;
    /** Highest approval limit an owner can set. */
    public static final BigDecimal MAX_APPROVAL_LIMIT = new BigDecimal("10000000");

    private CheckoutRules() {
    }

    /**
     * The approval rule: a buyer with an approval limit needs an Owner or Finance approval for any order
     * whose total, VAT included, is above the limit. No limit means no approval; other roles never need one.
     */
    public static boolean needsApproval(DistributorMember.Role role, BigDecimal approvalLimit, BigDecimal total) {
        return role == DistributorMember.Role.BUYER && approvalLimit != null && total != null
                && total.compareTo(approvalLimit) > 0;
    }

    public static LocalDate addBusinessDays(LocalDate from, int count) {
        LocalDate date = from;
        int added = 0;
        while (added < count) {
            date = date.plusDays(1);
            if (date.getDayOfWeek() != DayOfWeek.SATURDAY && date.getDayOfWeek() != DayOfWeek.SUNDAY) added++;
        }
        return date;
    }

    /**
     * Checks a requested delivery date (YYYY-MM-DD) against today in Dubai: null when fine, else
     * "invalid", "too_soon" or "too_late".
     */
    public static String requestedDateProblem(String value, LocalDate today) {
        if (value == null || !value.matches("\\d{4}-\\d{2}-\\d{2}")) return "invalid";
        LocalDate date;
        try {
            date = LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            return "invalid";
        }
        if (date.isBefore(addBusinessDays(today, MIN_REQUESTED_LEAD_DAYS))) return "too_soon";
        if (date.isAfter(today.plusDays(MAX_REQUESTED_AHEAD_DAYS))) return "too_late";
        return null;
    }
}
