package com.buyology.ecommerce.distributor.sellout;

import com.buyology.ecommerce.distributor.programme.ProgrammeCalendar;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.YearMonth;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The figures Dithari has received: the lines of every submitted, accepted or to-be-corrected report that has
 * any, oldest period first. Reseller purchases and the sell-out charts are worked out from these.
 */
@Component
public class SellOutData {

    public static final Set<SellOutReport.Status> REPORTED = EnumSet.of(SellOutReport.Status.SUBMITTED,
            SellOutReport.Status.ACCEPTED, SellOutReport.Status.NEEDS_CORRECTION);

    /** A month's submitted lines. */
    public record PeriodLines(YearMonth period, List<SellOutReportLine> lines) {}

    private final SellOutReportRepository reports;
    private final SellOutLineRepository lines;

    public SellOutData(SellOutReportRepository reports, SellOutLineRepository lines) {
        this.reports = reports;
        this.lines = lines;
    }

    @Transactional(readOnly = true)
    public List<PeriodLines> reported(UUID companyId) {
        List<SellOutReport> found = reports.findByCompanyIdAndStatusInOrderByPeriodAsc(companyId, REPORTED);
        if (found.isEmpty()) return List.of();
        Map<UUID, List<SellOutReportLine>> byReport = new HashMap<>();
        for (SellOutReportLine line : lines.findByReportIdInOrderByPositionAsc(found.stream().map(SellOutReport::getId).toList())) {
            byReport.computeIfAbsent(line.getReportId(), k -> new ArrayList<>()).add(line);
        }
        List<PeriodLines> out = new ArrayList<>();
        for (SellOutReport report : found) {
            List<SellOutReportLine> own = byReport.getOrDefault(report.getId(), List.of());
            YearMonth period = ProgrammeCalendar.parsePeriod(report.getPeriod());
            if (!own.isEmpty() && period != null) out.add(new PeriodLines(period, own));
        }
        return out;
    }
}
