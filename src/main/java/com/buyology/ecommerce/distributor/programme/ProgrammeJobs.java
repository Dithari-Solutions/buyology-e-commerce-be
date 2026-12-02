package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.common.scheduling.SchedulerLock;
import com.buyology.ecommerce.distributor.compliance.ComplianceService;
import com.buyology.ecommerce.distributor.lead.LeadService;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFileService;
import com.buyology.ecommerce.distributor.sellout.SellOutService;
import com.buyology.ecommerce.distributor.support.SupportService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.function.IntSupplier;

/**
 * The programme's scheduled runs, each claimed once across both servers with {@link SchedulerLock} (hourly ones
 * carry the hour in the task name, as CartReminderScheduler does). Every reminder is also recorded per record, so a
 * run that is repeated sends nothing twice. Switched off with {@code distributor.programme.jobs-enabled=false}.
 *
 * <p>Hourly: lead reminders and overdue notices; support auto-close and response-target notices.
 * Daily at 09:00 Dubai: sell-out due/overdue reminders; compliance document expiry; removal of uploads never attached.
 */
@Component
public class ProgrammeJobs {

    private static final Logger log = LoggerFactory.getLogger(ProgrammeJobs.class);

    private final ProgrammeProperties props;
    private final SchedulerLock lock;
    private final LeadService leads;
    private final SupportService support;
    private final SellOutService sellOut;
    private final ComplianceService compliance;
    private final ProgrammeFileService files;

    public ProgrammeJobs(ProgrammeProperties props, SchedulerLock lock, LeadService leads, SupportService support,
                         SellOutService sellOut, ComplianceService compliance, ProgrammeFileService files) {
        this.props = props;
        this.lock = lock;
        this.leads = leads;
        this.support = support;
        this.sellOut = sellOut;
        this.compliance = compliance;
        this.files = files;
    }

    @Scheduled(cron = "0 20 * * * *", zone = "UTC")
    public void hourly() {
        if (!props.isJobsEnabled()) return;
        Instant hour = Instant.now().truncatedTo(ChronoUnit.HOURS);
        if (!claim("distributor-programme-hourly-" + hour.atZone(ZoneOffset.UTC).getHour(), hour)) return;
        run("lead reminders", leads::remind);
        run("support sweep", support::sweep);
    }

    /** 05:00 UTC is 09:00 in Dubai. */
    @Scheduled(cron = "0 0 5 * * *", zone = "UTC")
    public void daily() {
        if (!props.isJobsEnabled()) return;
        Instant now = Instant.now();
        if (!claim("distributor-programme-daily", now)) return;
        run("sell-out reminders", sellOut::remind);
        run("document expiry", compliance::remind);
        run("unattached files", () -> files.purgeUnattached(Instant.now()));
    }

    private boolean claim(String task, Instant at) {
        try {
            return lock.claim(task, at.atZone(ZoneOffset.UTC).toLocalDate());
        } catch (Exception losingTheRace) {
            // A rolled-back REQUIRES_NEW claim can throw at its commit: the other server has this run.
            log.debug("[DISTRIBUTOR] {} is claimed by the other server", task);
            return false;
        }
    }

    private static void run(String name, IntSupplier job) {
        try {
            int done = job.getAsInt();
            if (done > 0) log.info("[DISTRIBUTOR] {}: {}", name, done);
        } catch (Exception e) {
            log.error("[DISTRIBUTOR] {} failed: {}", name, e.toString(), e);
        }
    }
}
