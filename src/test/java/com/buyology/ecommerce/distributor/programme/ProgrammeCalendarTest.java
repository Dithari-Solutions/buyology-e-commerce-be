package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.distributor.programme.ProgrammeCalendar.Quarter;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

/** Dubai calendar rules of the dashboard's programme/dates.ts and sell-out/periods.ts. */
class ProgrammeCalendarTest {

    @Test
    void theReportingPeriodTurnsOverAfterTheDueDayInDubai() {
        // 5 Dec 23:59 Dubai = 19:59 UTC: still November's report.
        assertThat(ProgrammeCalendar.currentPeriod(Instant.parse("2026-12-05T19:59:00Z"), 5)).isEqualTo(YearMonth.of(2026, 11));
        // 6 Dec 00:00 Dubai = 5 Dec 20:00 UTC: December's.
        assertThat(ProgrammeCalendar.currentPeriod(Instant.parse("2026-12-05T20:00:00Z"), 5)).isEqualTo(YearMonth.of(2026, 12));
    }

    @Test
    void aReportIsDueAtTheEndOfTheFifthOfTheNextMonth() {
        YearMonth november = YearMonth.of(2026, 11);
        assertThat(ProgrammeCalendar.dueDate(november, 5)).isEqualTo(LocalDate.of(2026, 12, 5));
        assertThat(ProgrammeCalendar.dueAt(november, 5)).isEqualTo(Instant.parse("2026-12-05T19:59:59.999Z"));
        assertThat(ProgrammeCalendar.periodEnd(november)).isEqualTo(Instant.parse("2026-11-30T20:00:00Z"));
        assertThat(ProgrammeCalendar.periodLabel(november)).isEqualTo("November 2026");
    }

    @Test
    void quartersParseShiftAndCountTheirDays() {
        Quarter q4 = ProgrammeCalendar.parseQuarter("2026-Q4");
        assertThat(q4.start()).isEqualTo(LocalDate.of(2026, 10, 1));
        assertThat(q4.end()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(q4.days()).isEqualTo(92);
        assertThat(q4.shift(1).id()).isEqualTo("2027-Q1");
        assertThat(q4.shift(-4).id()).isEqualTo("2025-Q4");
        assertThat(ProgrammeCalendar.quarterOf(LocalDate.of(2026, 2, 28)).id()).isEqualTo("2026-Q1");
        assertThat(ProgrammeCalendar.parseQuarter("2026-Q5")).isNull();
        assertThat(ProgrammeCalendar.parseQuarter("26-Q1")).isNull();
        assertThat(ProgrammeCalendar.parsePeriod("2026-13")).isNull();
        assertThat(ProgrammeCalendar.parsePeriod("2026-02")).isEqualTo(YearMonth.of(2026, 2));
    }
}
