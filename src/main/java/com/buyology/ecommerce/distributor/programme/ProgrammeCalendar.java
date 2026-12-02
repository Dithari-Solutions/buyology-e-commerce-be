package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.common.utils.BusinessZone;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dubai calendar arithmetic for targets, funds, reports and documents, as the dashboard's
 * {@code programme/dates.ts} and {@code sell-out/periods.ts}: a day, a month (period "YYYY-MM"), a quarter
 * ("YYYY-Qn") and a year all start at midnight in Dubai.
 */
public final class ProgrammeCalendar {

    public static final ZoneId ZONE = BusinessZone.ID;

    private static final Pattern QUARTER = Pattern.compile("^(\\d{4})-Q([1-4])$");
    private static final Pattern PERIOD = Pattern.compile("^(\\d{4})-(0[1-9]|1[0-2])$");

    private ProgrammeCalendar() {
    }

    /** A calendar quarter: id "2026-Q4", first and last day, number of days. */
    public record Quarter(String id, int year, int number, LocalDate start, LocalDate end, int days) {

        public static Quarter of(int year, int number) {
            LocalDate start = LocalDate.of(year, (number - 1) * 3 + 1, 1);
            LocalDate end = start.plusMonths(3).minusDays(1);
            return new Quarter(year + "-Q" + number, year, number, start, end,
                    (int) ChronoUnit.DAYS.between(start, end) + 1);
        }

        public Quarter shift(int quarters) {
            int index = year * 4 + (number - 1) + quarters;
            return of(Math.floorDiv(index, 4), Math.floorMod(index, 4) + 1);
        }
    }

    public static LocalDate today(Clock clock) {
        return LocalDate.now(clock.withZone(ZONE));
    }

    public static LocalDate dateOf(Instant at) {
        return at.atZone(ZONE).toLocalDate();
    }

    public static Instant startOf(LocalDate day) {
        return day.atStartOfDay(ZONE).toInstant();
    }

    /** The last millisecond of a Dubai day: what "by the end of the 5th" means. */
    public static Instant endOf(LocalDate day) {
        return startOf(day.plusDays(1)).minusMillis(1);
    }

    public static long daysBetween(LocalDate from, LocalDate to) {
        return ChronoUnit.DAYS.between(from, to);
    }

    public static Quarter quarterOf(LocalDate day) {
        return Quarter.of(day.getYear(), (day.getMonthValue() - 1) / 3 + 1);
    }

    /** The quarter an id names, or null when it is not "YYYY-Qn". */
    public static Quarter parseQuarter(String id) {
        if (id == null) return null;
        Matcher m = QUARTER.matcher(id.trim());
        if (!m.matches()) return null;
        int year = Integer.parseInt(m.group(1));
        if (year < 2000 || year > 2100) return null;
        return Quarter.of(year, Integer.parseInt(m.group(2)));
    }

    // ── reporting periods ────────────────────────────────────────────────────────

    /** The period a key names, or null when it is not "YYYY-MM". */
    public static YearMonth parsePeriod(String key) {
        if (key == null) return null;
        Matcher m = PERIOD.matcher(key.trim());
        if (!m.matches()) return null;
        int year = Integer.parseInt(m.group(1));
        if (year < 2000 || year > 2100) return null;
        return YearMonth.of(year, Integer.parseInt(m.group(2)));
    }

    public static String key(YearMonth period) {
        return period.toString();
    }

    public static YearMonth periodOf(Instant at) {
        return YearMonth.from(at.atZone(ZONE));
    }

    /** The first moment of the month, Dubai time. */
    public static Instant periodStart(YearMonth period) {
        return startOf(period.atDay(1));
    }

    /** The first moment of the next month, Dubai time. */
    public static Instant periodEnd(YearMonth period) {
        return startOf(period.plusMonths(1).atDay(1));
    }

    /** The day a month's report is due: {@code dueDay} of the following month. */
    public static LocalDate dueDate(YearMonth period, int dueDay) {
        return period.plusMonths(1).atDay(dueDay);
    }

    /** The deadline: the end of the due date, Dubai time. */
    public static Instant dueAt(YearMonth period, int dueDay) {
        return endOf(dueDate(period, dueDay));
    }

    /**
     * The period being reported now: the month whose deadline is the next to come. Until the due day that is
     * last month, from the day after it this month.
     */
    public static YearMonth currentPeriod(Instant now, int dueDay) {
        return periodOf(now.minus(dueDay, ChronoUnit.DAYS));
    }

    /** "October 2026", for email and notification texts (fixed English, like the dashboard's periodLabel). */
    public static String periodLabel(YearMonth period) {
        String month = period.getMonth().getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH);
        return month + " " + period.getYear();
    }
}
