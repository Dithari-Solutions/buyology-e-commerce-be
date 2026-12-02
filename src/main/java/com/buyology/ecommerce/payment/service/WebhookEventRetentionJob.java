package com.buyology.ecommerce.payment.service;

import com.buyology.ecommerce.payment.repository.PaymentWebhookEventRepository;
import com.buyology.ecommerce.quiqup.repository.QuiqupTestEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.function.IntSupplier;

/**
 * Keeps the two webhook logs from growing for ever.
 *
 * <p>Anyone can post to these endpoints, so what is stored for a rejected delivery has to age out.
 * That is {@code webhook.rejected-retention-days}, in both tables, and it covers the summaries that
 * rejected deliveries are stored as now. The whole bodies an earlier image kept stay: they are
 * evidence for audits still open. Signed Paymob rows are never deleted here: they are the audit trail
 * for disputes and reconciliation. Verified Quiqup rows hold recipients' names and addresses, so they
 * can go too, on their own setting, which defaults to keeping them: deleting genuine records for good
 * is a decision, not a default. Zero on either setting keeps those rows.
 *
 * <p>Both replicas run this, which is harmless: the deletes skip rows the other one holds.
 */
@Component
public class WebhookEventRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(WebhookEventRetentionJob.class);

    private static final int BATCH = 1000;
    /** A backlog then takes a few nights rather than one long one. */
    private static final int MAX_BATCHES_PER_TABLE = 200;

    private final PaymentWebhookEventRepository paymentEvents;
    private final QuiqupTestEventRepository quiqupEvents;
    private final int rejectedRetentionDays;
    private final int quiqupRetentionDays;

    public WebhookEventRetentionJob(PaymentWebhookEventRepository paymentEvents,
                                    QuiqupTestEventRepository quiqupEvents,
                                    @Value("${webhook.rejected-retention-days:30}") int rejectedRetentionDays,
                                    @Value("${quiqup.webhook-event-retention-days:0}") int quiqupRetentionDays) {
        this.paymentEvents = paymentEvents;
        this.quiqupEvents = quiqupEvents;
        this.rejectedRetentionDays = rejectedRetentionDays;
        this.quiqupRetentionDays = quiqupRetentionDays;
    }

    /** Daily at 03:40 (offset from the account, membership, supplier and page-view purge jobs). */
    @Scheduled(cron = "0 40 3 * * *")
    public void purge() {
        if (rejectedRetentionDays > 0) {
            Instant cutoff = Instant.now().minus(Duration.ofDays(rejectedRetentionDays));
            run("rejected Paymob", () -> paymentEvents.deleteRejectedBefore(cutoff, BATCH));
            run("rejected Quiqup", () -> quiqupEvents.deleteRejectedBefore(cutoff, BATCH));
        }
        if (quiqupRetentionDays > 0) {
            Instant cutoff = Instant.now().minus(Duration.ofDays(quiqupRetentionDays));
            run("verified Quiqup", () -> quiqupEvents.deleteVerifiedBefore(cutoff, BATCH));
        }
    }

    private void run(String rows, IntSupplier deleteOneBatch) {
        try {
            int total = 0;
            for (int i = 0; i < MAX_BATCHES_PER_TABLE; i++) {
                int deleted = deleteOneBatch.getAsInt();
                total += deleted;
                if (deleted < BATCH) break;
            }
            if (total > 0) {
                log.info("[WEBHOOK-PURGE] deleted {} {} webhook row(s)", total, rows);
            }
        } catch (Exception e) {
            log.error("[WEBHOOK-PURGE] {} rows failed: {}", rows, e.getMessage(), e);
        }
    }
}
