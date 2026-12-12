package com.tasklean.api.domain.notification;

import com.tasklean.api.auth.jwt.AuthPrincipal;
import com.tasklean.api.common.ApiResponse;
import com.tasklean.api.domain.notification.dto.NotificationResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * The caller's own in-app notifications — list, unread list, unread count and mark read. Every
 * endpoint resolves the user from the JWT principal and takes no user identifier, so no caller can
 * name another person's notifications.
 */
@Tag(name = "Notifications", description = "In-app notifications for the signed-in user.")
@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notificationService;

    /**
     * Lists the caller's notifications, newest first.
     *
     * @param principal the authenticated caller
     * @return {@code 200 OK} with the caller's notifications
     */
    @PreAuthorize("isAuthenticated()")
    @GetMapping
    public ResponseEntity<ApiResponse<List<NotificationResponse>>> getMyNotifications(
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(
                notificationService.getMyNotifications(principal.userId())));
    }

    /**
     * Lists the caller's unread notifications, newest first.
     *
     * @param principal the authenticated caller
     * @return {@code 200 OK} with the caller's unread notifications
     */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/unread")
    public ResponseEntity<ApiResponse<List<NotificationResponse>>> getMyUnreadNotifications(
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(
                notificationService.getMyUnreadNotifications(principal.userId())));
    }

    /**
     * Returns the caller's unread notification count.
     *
     * @param principal the authenticated caller
     * @return {@code 200 OK} with the unread count
     */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/unread/count")
    public ResponseEntity<ApiResponse<Long>> getMyUnreadCount(
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(
                notificationService.getMyUnreadCount(principal.userId())));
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
}
