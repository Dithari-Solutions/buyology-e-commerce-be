package com.buyology.ecommerce.activity.service;

import com.buyology.ecommerce.activity.domain.ActivityEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.UUID;

/**
 * Records a change to an order, a product or a store for the activity history.
 *
 * <ul>
 *   <li>Who did it is read here, on the caller's thread, where the security context is.</li>
 *   <li>Inside a transaction the entry is written only after it commits, so a change that fails and
 *       rolls back leaves no history behind. Outside one it is written straight away.</li>
 *   <li>The write itself is async, and nothing here ever throws: the history must never fail or slow
 *       the change it records.</li>
 * </ul>
 */
@Service
public class ActivityService {

    private static final Logger log = LoggerFactory.getLogger(ActivityService.class);
    static final int MAX_LABEL = 300;
    static final int MAX_NOTE = 1000;

    private final ActivityEventWriter writer;

    public ActivityService(ActivityEventWriter writer) {
        this.writer = writer;
    }

    /**
     * @param action     an {@link ActivityActions} code
     * @param entityType {@link ActivityActions#ORDER}, {@link ActivityActions#PRODUCT} or {@link ActivityActions#STORE}
     * @param entityId   the item's id
     * @param label      how people know it: order number, product title, store name
     * @param storeId    the store an order or a store-level change belongs to, or null
     * @param changes    the fields that changed, or null
     * @param note       the reason or comment given with the change, or null
     */
    public void record(String action, String entityType, Object entityId, String label, UUID storeId,
                       ActivityChanges changes, String note) {
        try {
            ActivityEvent e = new ActivityEvent();
            e.setId(UUID.randomUUID());
            e.setCreatedAt(Instant.now());
            e.setActorId(currentActorId());
            e.setAction(action);
            e.setEntityType(entityType);
            e.setEntityId(entityId == null ? null : String.valueOf(entityId));
            e.setEntityLabel(cut(label, MAX_LABEL));
            e.setStoreId(storeId);
            e.setChanges(changes == null ? null : changes.toJson());
            e.setNote(cut(note, MAX_NOTE));
            e.setOutcome("SUCCESS");
            afterCommit(e);
        } catch (Exception ex) {
            log.warn("Activity not recorded for action={}: {}", action, ex.getClass().getSimpleName());
        }
    }

    /** {@link #record} for a change that only has fields to tell. */
    public void record(String action, String entityType, Object entityId, String label, UUID storeId,
                       ActivityChanges changes) {
        record(action, entityType, entityId, label, storeId, changes, null);
    }

    private void afterCommit(ActivityEvent e) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    writer.write(e);
                }
            });
        } else {
            writer.write(e);
        }
    }

    /** The signed-in account's user id, as JwtAuthenticationFilter sets it; null for the server. */
    static UUID currentActorId() {
        try {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.getPrincipal() instanceof UUID id) return id;
        } catch (Exception ignored) {
            // no security context: the server or a scheduled job
        }
        return null;
    }

    static String cut(String s, int max) {
        if (s == null) return null;
        String t = s.strip();
        if (t.isEmpty()) return null;
        return t.length() > max ? t.substring(0, max - 1) + "…" : t;
    }
}
