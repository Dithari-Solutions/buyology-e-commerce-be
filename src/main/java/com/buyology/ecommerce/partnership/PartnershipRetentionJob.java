package com.buyology.ecommerce.partnership;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes partner applications once they are older than the period the owner chose.
 *
 * <p>Off by default ({@code app.partnership.retention-days} = 0): erasing applications for good is a
 * decision for the owner, together with the privacy notice that tells applicants about it. Both
 * replicas run this, which is harmless: a delete of rows already gone deletes nothing.
 */
@Component
public class PartnershipRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(PartnershipRetentionJob.class);

    private final PartnershipRequestService service;
    private final int retentionDays;

    public PartnershipRetentionJob(PartnershipRequestService service,
                                   @Value("${app.partnership.retention-days:0}") int retentionDays) {
        this.service = service;
        this.retentionDays = retentionDays;
    }

    @Scheduled(cron = "${app.partnership.retention-cron:0 40 3 * * *}")
    public void purge() {
        if (retentionDays <= 0) {
            return;
        }
        int deleted = service.deleteOlderThan(retentionDays);
        if (deleted > 0) {
            log.info("[PARTNERSHIP] Deleted {} application(s) older than {} days", deleted, retentionDays);
        }
    }
}
