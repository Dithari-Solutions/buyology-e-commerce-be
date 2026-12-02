package com.buyology.ecommerce.distributor.programme;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Settings of the distributor programme and network ({@code distributor.programme.*}): the owner decisions
 * behind targets and rebates, marketing funds, leads, sell-out reports, documents and support. Defaults are the
 * distributor dashboard's {@code programme/config.ts} values. Nothing here reaches outside the platform; the
 * reminder jobs only email the distributor's own team and Dithari staff.
 */
@Component
@ConfigurationProperties(prefix = "distributor.programme")
public class ProgrammeProperties {

    private static final Logger log = LoggerFactory.getLogger(ProgrammeProperties.class);

    public static final String DEFAULT_REBATE_TIERS = "90:1,100:2,120:3";
    public static final String DEFAULT_SUPPORT_HOURS = "urgent:4,high:8,normal:24,low:48";
    public static final int MDF_MAX_PROOFS = 5;
    public static final int SUPPORT_MAX_ATTACHMENTS = 3;

    public enum Priority { URGENT, HIGH, NORMAL, LOW }

    /** One step of the rebate scale: from this achievement (percent of target), this rate (percent of purchases). */
    public record RebateTier(BigDecimal fromPercent, BigDecimal ratePercent) {}

    /** Run the reminder, expiry and auto-close jobs. Off stops every programme email that is not a direct reply. */
    private boolean jobsEnabled = true;
    /** Hours a distributor has to accept or decline a lead. */
    private int leadResponseHours = 48;
    /** A reminder goes out when a lead has this many hours left or fewer. */
    private int leadReminderHours = 12;
    /** Under this many hours left, a lead shows as "due soon". */
    private int leadDueSoonHours = 6;
    /** A month's sell-out report is due by the end of this day of the next month (1–28). */
    private int sellOutDueDay = 5;
    /** No sell-out report is asked for before this month (YYYY-MM). Blank = from the month the company joined. */
    private String sellOutFirstPeriod = "";
    /** The "report due" reminder goes out this many days before the deadline. */
    private int sellOutReminderDays = 7;
    /** Days to resubmit after Dithari asks for a correction (never before the due date). */
    private int sellOutCorrectionDays = 5;
    /** The rebate scale, "fromPercent:ratePercent" pairs. */
    private String rebateTiers = DEFAULT_REBATE_TIERS;
    /** Marketing funds accrue at this percent of the calendar year's purchases. */
    private BigDecimal mdfAccrualPercent = BigDecimal.ONE;
    /** Approved compliance documents expiring within this many days are flagged. */
    private int documentExpiryWarningDays = 30;
    /** Dithari's response target per ticket priority, "priority:hours" pairs. */
    private String supportResponseHours = DEFAULT_SUPPORT_HOURS;
    /** A resolved ticket can be reopened for this many days; then it closes. */
    private int supportReopenDays = 7;
    /** Dithari support addresses told about new tickets and replies. Empty = distributor.notify-emails. */
    private List<String> supportNotifyEmails = new ArrayList<>();
    /** The discounts of the three reseller price levels for a company that has not set its own. */
    private String resellerDiscounts = "5,10,15";

    // ── parsed values ────────────────────────────────────────────────────────────

    /** The rebate scale, lowest step first. An unreadable setting falls back to the default scale. */
    public List<RebateTier> rebateTierList() {
        List<RebateTier> tiers = parseTiers(rebateTiers);
        if (tiers.isEmpty()) {
            log.warn("[DISTRIBUTOR] distributor.programme.rebate-tiers '{}' is unreadable; using {}", rebateTiers,
                    DEFAULT_REBATE_TIERS);
            tiers = parseTiers(DEFAULT_REBATE_TIERS);
        }
        return tiers;
    }

    static List<RebateTier> parseTiers(String value) {
        List<RebateTier> tiers = new ArrayList<>();
        if (value == null || value.isBlank()) return tiers;
        try {
            for (String pair : value.split(",")) {
                String[] parts = pair.trim().split(":");
                if (parts.length != 2) return List.of();
                BigDecimal from = new BigDecimal(parts[0].trim());
                BigDecimal rate = new BigDecimal(parts[1].trim());
                if (from.signum() <= 0 || rate.signum() < 0 || rate.compareTo(new BigDecimal("100")) > 0) return List.of();
                tiers.add(new RebateTier(ProgrammeInput.plain(from), ProgrammeInput.plain(rate)));
            }
        } catch (NumberFormatException e) {
            return List.of();
        }
        tiers.sort(Comparator.comparing(RebateTier::fromPercent));
        return List.copyOf(tiers);
    }

    /** Response target in hours per priority; an unreadable setting falls back to the default targets. */
    public Map<Priority, Integer> supportHours() {
        Map<Priority, Integer> hours = parseHours(supportResponseHours);
        if (hours.size() != Priority.values().length) {
            Map<Priority, Integer> defaults = parseHours(DEFAULT_SUPPORT_HOURS);
            defaults.putAll(hours);
            hours = defaults;
        }
        return hours;
    }

    static Map<Priority, Integer> parseHours(String value) {
        Map<Priority, Integer> out = new EnumMap<>(Priority.class);
        if (value == null) return out;
        for (String pair : value.split(",")) {
            String[] parts = pair.trim().split(":");
            if (parts.length != 2) continue;
            try {
                Priority priority = Priority.valueOf(parts[0].trim().toUpperCase(Locale.ROOT));
                int h = Integer.parseInt(parts[1].trim());
                if (h > 0 && h <= 24 * 30) out.put(priority, h);
            } catch (IllegalArgumentException ignored) {
                // an unknown priority or a bad number is skipped; the default fills it in
            }
        }
        return out;
    }

    /** The default discounts of level 1, 2 and 3 (percent). */
    public List<BigDecimal> defaultResellerDiscounts() {
        List<BigDecimal> out = new ArrayList<>();
        try {
            for (String part : resellerDiscounts.split(",")) out.add(new BigDecimal(part.trim()));
        } catch (RuntimeException e) {
            out.clear();
        }
        if (out.size() != 3 || out.stream().anyMatch(d -> d.signum() < 0 || d.compareTo(new BigDecimal("90")) > 0)) {
            return List.of(new BigDecimal("5"), new BigDecimal("10"), new BigDecimal("15"));
        }
        return out;
    }

    public int safeSellOutDueDay() {
        return Math.min(Math.max(sellOutDueDay, 1), 28);
    }

    // ── getters and setters (bound by Spring) ────────────────────────────────────

    public boolean isJobsEnabled() { return jobsEnabled; }
    public void setJobsEnabled(boolean jobsEnabled) { this.jobsEnabled = jobsEnabled; }
    public int getLeadResponseHours() { return leadResponseHours; }
    public void setLeadResponseHours(int leadResponseHours) { this.leadResponseHours = leadResponseHours; }
    public int getLeadReminderHours() { return leadReminderHours; }
    public void setLeadReminderHours(int leadReminderHours) { this.leadReminderHours = leadReminderHours; }
    public int getLeadDueSoonHours() { return leadDueSoonHours; }
    public void setLeadDueSoonHours(int leadDueSoonHours) { this.leadDueSoonHours = leadDueSoonHours; }
    public int getSellOutDueDay() { return sellOutDueDay; }
    public void setSellOutDueDay(int sellOutDueDay) { this.sellOutDueDay = sellOutDueDay; }
    public String getSellOutFirstPeriod() { return sellOutFirstPeriod; }
    public void setSellOutFirstPeriod(String sellOutFirstPeriod) { this.sellOutFirstPeriod = sellOutFirstPeriod; }
    public int getSellOutReminderDays() { return sellOutReminderDays; }
    public void setSellOutReminderDays(int sellOutReminderDays) { this.sellOutReminderDays = sellOutReminderDays; }
    public int getSellOutCorrectionDays() { return sellOutCorrectionDays; }
    public void setSellOutCorrectionDays(int sellOutCorrectionDays) { this.sellOutCorrectionDays = sellOutCorrectionDays; }
    public String getRebateTiers() { return rebateTiers; }
    public void setRebateTiers(String rebateTiers) { this.rebateTiers = rebateTiers; }
    public BigDecimal getMdfAccrualPercent() { return mdfAccrualPercent; }
    public void setMdfAccrualPercent(BigDecimal mdfAccrualPercent) {
        this.mdfAccrualPercent = mdfAccrualPercent == null || mdfAccrualPercent.signum() < 0 ? BigDecimal.ZERO : mdfAccrualPercent;
    }
    public int getDocumentExpiryWarningDays() { return documentExpiryWarningDays; }
    public void setDocumentExpiryWarningDays(int documentExpiryWarningDays) { this.documentExpiryWarningDays = documentExpiryWarningDays; }
    public String getSupportResponseHours() { return supportResponseHours; }
    public void setSupportResponseHours(String supportResponseHours) { this.supportResponseHours = supportResponseHours; }
    public int getSupportReopenDays() { return supportReopenDays; }
    public void setSupportReopenDays(int supportReopenDays) { this.supportReopenDays = supportReopenDays; }
    public List<String> getSupportNotifyEmails() { return supportNotifyEmails; }
    public void setSupportNotifyEmails(List<String> supportNotifyEmails) {
        this.supportNotifyEmails = supportNotifyEmails == null ? new ArrayList<>() : supportNotifyEmails;
    }
    public String getResellerDiscounts() { return resellerDiscounts; }
    public void setResellerDiscounts(String resellerDiscounts) { this.resellerDiscounts = resellerDiscounts; }
}
