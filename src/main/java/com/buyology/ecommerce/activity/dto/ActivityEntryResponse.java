package com.buyology.ecommerce.activity.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One entry of the activity history, as the dashboard reads it ({@code ActivityEntry} in its
 * {@code src/activity/activityText.ts}). Names are looked up when read: null for the server, or for a
 * deleted account (the dashboard then says "A staff member"). No IP address or browser: those stay in
 * Sentinel.
 */
public record ActivityEntryResponse(
        UUID id,
        Instant at,
        UUID actorId,
        String actorName,
        String actorEmail,
        String action,
        String entityType,
        String entityId,
        String entityLabel,
        UUID storeId,
        String storeName,
        List<Change> changes,
        String note,
        String outcome) {

    public record Change(String field, String from, String to) {
    }
}
