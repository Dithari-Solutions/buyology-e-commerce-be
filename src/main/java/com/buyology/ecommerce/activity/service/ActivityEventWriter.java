package com.buyology.ecommerce.activity.service;

import com.buyology.ecommerce.activity.domain.ActivityEvent;
import com.buyology.ecommerce.activity.repository.ActivityEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/**
 * Saves activity entries off the request thread, so recording never slows the change it records.
 * Everything that depends on the request (who did it) is read by {@link ActivityService} first,
 * because the pool thread has neither the request nor the security context.
 */
@Component
public class ActivityEventWriter {

    private static final Logger log = LoggerFactory.getLogger(ActivityEventWriter.class);

    private final ActivityEventRepository repo;

    public ActivityEventWriter(ActivityEventRepository repo) {
        this.repo = repo;
    }

    @Async
    public void write(ActivityEvent event) {
        save(event);
    }

    /** The same save, on the caller's thread (the copy from audit_events already runs off-thread). */
    public void save(ActivityEvent event) {
        try {
            repo.save(event);
        } catch (Exception e) {
            log.warn("Activity entry not saved for action={}: {}", event.getAction(), e.getClass().getSimpleName());
        }
    }
}
