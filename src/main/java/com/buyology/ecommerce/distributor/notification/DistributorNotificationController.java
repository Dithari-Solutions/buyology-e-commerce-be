package com.buyology.ecommerce.distributor.notification;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.distributor.access.DistributorAccess;
import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier.FeedView;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier.NotificationView;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier.PrefsInput;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier.PrefsView;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier.ReadAllView;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier.UnreadView;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;

/** The signed-in member's own notification feed and email preferences. */
@RestController
@RequestMapping("/api/distributor")
@PreAuthorize("hasRole('DISTRIBUTOR')")
public class DistributorNotificationController {

    private final DistributorAccess access;
    private final DistributorNotifier notifier;

    public DistributorNotificationController(DistributorAccess access, DistributorNotifier notifier) {
        this.access = access;
        this.notifier = notifier;
    }

    @GetMapping("/notifications")
    public ResponseEntity<ApiResponse<FeedView>> feed(@RequestParam(defaultValue = "false") boolean unread,
                                                      @RequestParam(defaultValue = "50") int limit,
                                                      @RequestParam(required = false) String before) {
        DistributorPrincipal me = access.require(DistributorAction.NOTIFICATIONS_VIEW);
        Instant cursor = null;
        if (before != null && !before.isBlank()) {
            try {
                cursor = Instant.parse(before.trim());
            } catch (DateTimeParseException e) {
                throw DistributorException.invalid("before", "before must be an ISO-8601 instant");
            }
        }
        return ApiResponse.success(notifier.feed(me, unread, limit, cursor), "Notifications");
    }

    @GetMapping("/notifications/unread-count")
    public ResponseEntity<ApiResponse<UnreadView>> unread() {
        DistributorPrincipal me = access.require(DistributorAction.NOTIFICATIONS_VIEW);
        return ApiResponse.success(notifier.unread(me), "Unread notifications");
    }

    @PostMapping("/notifications/{id}/read")
    public ResponseEntity<ApiResponse<NotificationView>> read(@PathVariable UUID id) {
        DistributorPrincipal me = access.require(DistributorAction.NOTIFICATIONS_VIEW);
        return ApiResponse.success(notifier.markRead(me, id), "Notification read");
    }

    @PostMapping("/notifications/read-all")
    public ResponseEntity<ApiResponse<ReadAllView>> readAll() {
        DistributorPrincipal me = access.require(DistributorAction.NOTIFICATIONS_VIEW);
        return ApiResponse.success(notifier.markAllRead(me), "All notifications read");
    }

    @GetMapping("/notification-preferences")
    public ResponseEntity<ApiResponse<PrefsView>> prefs() {
        DistributorPrincipal me = access.require(DistributorAction.NOTIFICATIONS_VIEW);
        return ApiResponse.success(notifier.prefs(me), "Notification preferences");
    }

    @PutMapping("/notification-preferences")
    public ResponseEntity<ApiResponse<PrefsView>> savePrefs(@RequestBody PrefsInput input) {
        DistributorPrincipal me = access.require(DistributorAction.NOTIFICATIONS_VIEW);
        return ApiResponse.success(notifier.savePrefs(me, input), "Notification preferences saved");
    }
}
