package com.buyology.ecommerce.monitor;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Sentinel's audit pull: {@code GET /internal/monitor/audit-events?after=&afterId=&limit=}.
 *
 * <p>For the monitor token only, which works on this path alone. The rule in SecurityConfig already
 * says so; the annotation is the second lock, should that rule ever be edited by mistake. The public
 * edge refuses {@code /internal/*} as well, so this answers over WireGuard and nowhere else.
 *
 * <p>The parameters are parsed here rather than bound, so every bad value is a 400 with a reason, and
 * never a 500 from a type conversion.
 */
@Hidden
@RestController
@RequestMapping("/internal/monitor")
public class MonitorAuditController {

    private static final Pattern ID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final MonitorAuditFeed feed;

    public MonitorAuditController(MonitorAuditFeed feed) {
        this.feed = feed;
    }

    // JSON is the contract, whatever the caller's Accept says and whichever converters are present.
    @GetMapping(value = "/audit-events", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('MONITOR')")
    public ResponseEntity<?> auditEvents(@RequestParam(required = false) String after,
                                         @RequestParam(required = false) String afterId,
                                         @RequestParam(required = false) String limit) {
        Instant cursorAt;
        UUID cursorId;
        int size;
        try {
            cursorAt = instant(after);
            cursorId = id(afterId);
            if (cursorId != null && cursorAt == null) {
                throw new IllegalArgumentException("afterId needs after");
            }
            size = limit(limit);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().cacheControl(CacheControl.noStore())
                    .body(Map.of("error", e.getMessage()));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(feed.page(cursorAt, cursorId, size));
    }

    private static Instant instant(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException e) {
            try {
                return OffsetDateTime.parse(value).toInstant();
            } catch (DateTimeParseException again) {
                throw new IllegalArgumentException("after must be an ISO-8601 instant, such as 2026-11-22T10:00:00.123Z");
            }
        }
    }

    private static UUID id(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        // UUID.fromString alone takes short forms such as 1-1-1-1-1, which are not ids this table holds.
        if (!ID.matcher(value).matches()) {
            throw new IllegalArgumentException("afterId must be a UUID");
        }
        return UUID.fromString(value);
    }

    private static int limit(String value) {
        if (value == null || value.isBlank()) {
            return MonitorAuditFeed.DEFAULT_LIMIT;
        }
        int size;
        try {
            size = Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("limit must be a whole number from 1 to " + MonitorAuditFeed.MAX_LIMIT);
        }
        if (size < 1 || size > MonitorAuditFeed.MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be a whole number from 1 to " + MonitorAuditFeed.MAX_LIMIT);
        }
        return size;
    }
}
