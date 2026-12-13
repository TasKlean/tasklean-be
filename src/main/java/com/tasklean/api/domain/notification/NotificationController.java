package com.tasklean.api.domain.notification;

import com.tasklean.api.auth.jwt.AuthPrincipal;
import com.tasklean.api.common.ApiResponse;
import com.tasklean.api.domain.device.DevicePresence;
import com.tasklean.api.domain.notification.dto.NotificationPage;
import com.tasklean.api.domain.notification.dto.NotificationQueryRequest;
import com.tasklean.api.domain.notification.dto.NotificationResponse;
import com.tasklean.api.domain.notification.dto.NotificationSummaryResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * The caller's own in-app notifications - the badge, the list, and marking them read. Every
 * endpoint resolves the user from the JWT principal and takes no user identifier, so no caller can
 * name another person's notifications.
 */
@Tag(name = "Notifications", description = "In-app notifications for the signed-in user.")
@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notificationService;
    private final DevicePresence devicePresence;

    /**
     * Returns the caller's unread count and the moment of their newest notification. The call a
     * client polls on a timer, so it reads two aggregates and no notifications.
     *
     * @param principal the authenticated caller
     * @return {@code 200 OK} with the summary
     */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/summary")
    public ResponseEntity<ApiResponse<NotificationSummaryResponse>> getMySummary(
            @AuthenticationPrincipal AuthPrincipal principal) {
        // The poll is also the best signal that somebody has the app open, which is what suppresses
        // a push to a device already looking at it.
        devicePresence.seen(principal.userId());
        return ResponseEntity.ok(ApiResponse.success(
                notificationService.getMySummary(principal.userId())));
    }

    /**
     * Returns a page of the caller's notifications, newest first.
     *
     * @param principal the authenticated caller
     * @param query     the cursor, the unread filter and the page size
     * @return {@code 200 OK} with the page
     */
    @PreAuthorize("isAuthenticated()")
    @GetMapping
    public ResponseEntity<ApiResponse<NotificationPage>> getMyNotifications(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @ParameterObject NotificationQueryRequest query) {
        return ResponseEntity.ok(ApiResponse.success(
                notificationService.getMyNotifications(principal.userId(), query)));
    }

    /**
     * Marks one of the caller's notifications as read.
     *
     * @param principal the authenticated caller
     * @param uid       the notification's uid
     * @return {@code 200 OK} with the updated notification
     */
    @PreAuthorize("isAuthenticated()")
    @PatchMapping("/{uid}/read")
    public ResponseEntity<ApiResponse<NotificationResponse>> markAsRead(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String uid) {
        return ResponseEntity.ok(ApiResponse.success(
                notificationService.markAsRead(principal.userId(), uid)));
    }

    /**
     * Marks every unread notification of the caller's as read.
     *
     * @param principal the authenticated caller
     * @return {@code 200 OK} with how many were marked
     */
    @PreAuthorize("isAuthenticated()")
    @PostMapping("/read-all")
    public ResponseEntity<ApiResponse<Long>> markAllAsRead(
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(
                notificationService.markAllAsRead(principal.userId())));
    }
}
