package com.buyology.ecommerce.payment.service;

import com.buyology.ecommerce.payment.repository.PaymentWebhookEventRepository;
import com.buyology.ecommerce.quiqup.repository.QuiqupTestEventRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.scheduling.annotation.Scheduled;

import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

/**
 * Rejected deliveries age out, and genuine ones are a separate decision.
 *
 * <p>Signed Paymob rows are the audit trail and are never touched here. Signed Quiqup rows hold
 * recipients' names and addresses, so they go too, on their own longer setting.
 */
class WebhookEventRetentionJobTest {

    private final PaymentWebhookEventRepository payments = mock(PaymentWebhookEventRepository.class);
    private final QuiqupTestEventRepository quiqup = mock(QuiqupTestEventRepository.class);

    private static void assertAboutDaysAgo(Instant cutoff, int days) {
        long skew = Duration.between(cutoff, Instant.now().minus(Duration.ofDays(days))).abs().toSeconds();
        assertTrue(skew < 60, "cutoff " + cutoff + " is not " + days + " days ago");
    }

    @Test
    void eachKindOfRowUsesItsOwnWindow() {
        new WebhookEventRetentionJob(payments, quiqup, 30, 90).purge();

        ArgumentCaptor<Instant> paymentCutoff = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> rejectedCutoff = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> verifiedCutoff = ArgumentCaptor.forClass(Instant.class);
        verify(payments).deleteRejectedBefore(paymentCutoff.capture(), anyInt());
        verify(quiqup).deleteRejectedBefore(rejectedCutoff.capture(), anyInt());
        verify(quiqup).deleteVerifiedBefore(verifiedCutoff.capture(), anyInt());
        assertAboutDaysAgo(paymentCutoff.getValue(), 30);
        assertAboutDaysAgo(rejectedCutoff.getValue(), 30);
        assertAboutDaysAgo(verifiedCutoff.getValue(), 90);
    }

    @Test
    void signedPaymobRowsAreNeverDeleted() throws Exception {
        new WebhookEventRetentionJob(payments, quiqup, 30, 90).purge();

        // No general delete is reachable from the job, and the one that exists says so in its SQL.
        verify(payments, never()).deleteAll();
        verify(payments, never()).deleteAllInBatch();
        verify(payments, never()).deleteById(any());
        Method delete = PaymentWebhookEventRepository.class
                .getMethod("deleteRejectedBefore", Instant.class, int.class);
        String sql = delete.getAnnotation(Query.class).value();
        assertTrue(sql.contains("hmac_valid = false"), sql);
    }

    /** Anything older is evidence for the open audits, and deleting it is not this job's decision. */
    @Test
    void onlyTheSummariesThisCodeWritesAreEverDeletedAsRejected() throws Exception {
        for (Class<?> repository : new Class<?>[]{PaymentWebhookEventRepository.class, QuiqupTestEventRepository.class}) {
            String sql = repository.getMethod("deleteRejectedBefore", Instant.class, int.class)
                    .getAnnotation(Query.class).value();
            assertTrue(sql.contains("payload ->> 'rejected' = 'true'"), sql);
        }
    }

    @Test
    void itKeepsGoingUntilABatchComesBackShort() {
        when(payments.deleteRejectedBefore(any(), anyInt())).thenReturn(1000, 1000, 7);

        new WebhookEventRetentionJob(payments, quiqup, 30, 90).purge();

        verify(payments, times(3)).deleteRejectedBefore(any(), anyInt());
    }

    @Test
    void oneRunHasACeilingSoABacklogTakesDaysNotOneLongNight() {
        when(payments.deleteRejectedBefore(any(), anyInt())).thenReturn(1000);

        new WebhookEventRetentionJob(payments, quiqup, 30, 90).purge();

        verify(payments, atMost(200)).deleteRejectedBefore(any(), anyInt());
    }

    @Test
    void zeroDaysKeepsThatKindOfRow() {
        new WebhookEventRetentionJob(payments, quiqup, 0, 0).purge();

        verifyNoInteractions(payments, quiqup);
    }

    @Test
    void theVerifiedQuiqupWindowCanBeOffOnItsOwn() {
        new WebhookEventRetentionJob(payments, quiqup, 30, 0).purge();

        verify(quiqup).deleteRejectedBefore(any(), anyInt());
        verify(quiqup, never()).deleteVerifiedBefore(any(), anyInt());
    }

    @Test
    void oneTableFailingDoesNotStopTheNext() {
        when(payments.deleteRejectedBefore(any(), anyInt())).thenThrow(new IllegalStateException("db"));

        assertDoesNotThrow(() -> new WebhookEventRetentionJob(payments, quiqup, 30, 90).purge());

        verify(quiqup).deleteRejectedBefore(any(), anyInt());
    }

    @Test
    void itIsActuallyScheduled() {
        boolean scheduled = Arrays.stream(WebhookEventRetentionJob.class.getMethods())
                .anyMatch(m -> m.isAnnotationPresent(Scheduled.class));

        assertTrue(scheduled, "a retention job nobody runs retains everything");
    }
}
