package com.buyology.ecommerce.notification.controller;

import com.buyology.ecommerce.auth.service.TokenService;
import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.notification.domain.NotificationHistory;
import com.buyology.ecommerce.notification.domain.UserPushToken.DeviceType;
import com.buyology.ecommerce.notification.repository.NotificationHistoryRepository;
import com.buyology.ecommerce.notification.service.PushTokenService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * Allows customer devices to register their FCM token and retrieve notification history.
 */
@RestController
@RequestMapping("/api/v1/notifications")
public class PushTokenController {

    private final PushTokenService pushTokenService;
    private final NotificationHistoryRepository historyRepository;
    private final TokenService tokenService;

    public PushTokenController(PushTokenService pushTokenService, NotificationHistoryRepository historyRepository,
                               TokenService tokenService) {
        this.pushTokenService = pushTokenService;
        this.historyRepository = historyRepository;
        this.tokenService = tokenService;
    }

    /**
     * Get the notification history for the authenticated user.
     */
    @GetMapping("/history")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<List<NotificationHistory>>> getHistory(
            @AuthenticationPrincipal UUID userId) {
        return ApiResponse.success(historyRepository.findByUserIdOrderByCreatedAtDesc(userId), "Notification history retrieved");
    }

    /**
     * Mark every notification in the caller's history as read.
     */
    @PutMapping("/history/read-all")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Integer>> markAllRead(@AuthenticationPrincipal UUID userId) {
        return ApiResponse.success(historyRepository.markAllRead(userId), "All notifications marked read");
    }

    /**
     * Mark a notification as read.
     */
    @PutMapping("/history/{id}/read")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Void>> markAsRead(
            @AuthenticationPrincipal UUID userId,
            @PathVariable UUID id) {
        historyRepository.findById(id).ifPresent(n -> {
            if (n.getUserId().equals(userId)) {
                n.setRead(true);
                historyRepository.save(n);
            }
        });
        return ApiResponse.success(null, "Notification marked as read");
    }

    /**
     * Delete a notification from the authenticated user's history.
     */
    @DeleteMapping("/history/{id}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Void>> deleteNotification(
            @AuthenticationPrincipal UUID userId,
            @PathVariable UUID id) {
        historyRepository.findById(id).ifPresent(n -> {
            if (n.getUserId().equals(userId)) {
                historyRepository.delete(n);
            }
        });
        return ApiResponse.success(null, "Notification deleted");
    }

    /**
     * Get the count of unread notifications for the authenticated user.
     */
    @GetMapping("/unread-count")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Long>> getUnreadCount(
            @AuthenticationPrincipal UUID userId) {
        return ApiResponse.success(historyRepository.countByUserIdAndIsReadFalse(userId), "Unread count retrieved");
    }

    /**
     * Register or update the FCM push token for the authenticated customer's device.
     *
     * <p>The token is taken away from any other account first, and remembered with the sign-in session of
     * this request's access token, so signing out of that session removes it (see {@link PushTokenService}).
     */
    @PostMapping("/register-token")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Void>> registerToken(
            @AuthenticationPrincipal UUID userId,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @Valid @RequestBody RegisterTokenRequest request) {

        pushTokenService.register(userId, sessionOf(authorization), request.fcmToken(), request.deviceType());

        return ApiResponse.success(null, "Push token registered");
    }

    /** The sign-in session named by the bearer token this request was authenticated with, or null. */
    private UUID sessionOf(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return null;
        }
        return tokenService.getSessionId(authorization.substring(7));
    }

    /**
     * Remove the FCM token for the authenticated user's device (e.g. on logout).
     */
    @DeleteMapping("/register-token")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Void>> removeToken(
            @AuthenticationPrincipal UUID userId,
            @RequestParam DeviceType deviceType) {

        pushTokenService.unregister(userId, deviceType);

        return ApiResponse.success(null, "Push token removed");
    }

    public record RegisterTokenRequest(
            // The column holds 512 characters: a longer value was a 500 at the insert.
            @NotBlank @Size(max = 512) String fcmToken,
            @NotNull DeviceType deviceType
    ) {}
}
