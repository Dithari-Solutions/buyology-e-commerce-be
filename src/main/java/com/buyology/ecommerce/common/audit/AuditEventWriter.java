package com.buyology.ecommerce.common.audit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

    public AuditEventWriter(AuditEventRepository repo) {
        this.repo = repo;
    }

    @Async
    public void write(AuditEvent event) {
        try {
            repo.save(event);
        } catch (Exception e) {
            log.warn("AuditService write failed for action={}: {}", event.getAction(), e.getMessage());
        }
    }
}
