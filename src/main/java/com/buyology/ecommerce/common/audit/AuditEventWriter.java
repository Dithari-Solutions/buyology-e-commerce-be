package com.buyology.ecommerce.common.audit;

import com.buyology.ecommerce.activity.service.AuditActivityCopy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/**
 * Saves audit events off the request thread, so audit never slows the request it records.
 *
 * <p>Only the write is async. Everything that depends on the request (who, from where) is read by
 * {@link AuditService} before the event gets here, because the pool thread has neither the request
 * nor the security context.
 */
@Component
public class AuditEventWriter {

    private static final Logger log = LoggerFactory.getLogger(AuditEventWriter.class);

    private final AuditEventRepository repo;
    /** Copies staff account and role changes into the activity history; absent in narrow test contexts. */
    private AuditActivityCopy activityCopy;

    public AuditEventWriter(AuditEventRepository repo) {
        this.repo = repo;
    }

    @Autowired(required = false)
    public void setActivityCopy(AuditActivityCopy activityCopy) {
        this.activityCopy = activityCopy;
    }

    @Async
    public void write(AuditEvent event) {
        AuditEvent saved;
        try {
            saved = repo.save(event);
        } catch (Exception e) {
            log.warn("AuditService write failed for action={}: {}", event.getAction(), e.getMessage());
            return;
        }
        if (activityCopy != null && saved != null && AuditActivityCopy.wanted(saved.getAction(), saved.getOutcome())) {
            activityCopy.copy(saved.getId(), saved.getCreatedAt(), saved.getActorId(), saved.getAction(),
                    saved.getEntityType(), saved.getEntityId(), saved.getMetadata());
        }
    }
}
