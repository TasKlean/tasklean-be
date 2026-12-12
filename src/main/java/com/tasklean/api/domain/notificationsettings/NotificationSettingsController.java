package com.tasklean.api.domain.notificationsettings;

import com.tasklean.api.auth.jwt.AuthPrincipal;
import com.tasklean.api.common.ApiResponse;
import com.tasklean.api.domain.notificationsettings.dto.NotificationSettingsRequest;
import com.tasklean.api.domain.notificationsettings.dto.NotificationSettingsResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * The caller's own account-wide notification settings: which channels carry which events, when to
 * stay quiet, and how often to deliver. Both endpoints resolve the user from the JWT principal
 * and take no user identifier, so nobody can read or change anyone else's.
 *
 * <p>Per-group overrides live on the membership instead, under
 * {@code /api/group-members/{memberUid}/settings}.
 */
@Tag(name = "Notification settings", description = "The caller's own account-wide notification settings.")
@RestController
@RequestMapping("/api/notification-settings")
@RequiredArgsConstructor
public class NotificationSettingsController {

    private final NotificationSettingsService notificationSettingsService;

    /**
     * Reads the caller's configuration, with every configurable event resolved against their
     * overrides and the catalog's defaults.
     *
     * @param principal the authenticated caller
     * @return {@code 200 OK} with the overrides and one resolved entry per configurable event
     */
    @PreAuthorize("isAuthenticated()")
    @GetMapping
    public ResponseEntity<ApiResponse<NotificationSettingsResponse>> getMyNotificationSettings(
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(
                notificationSettingsService.getMySettings(principal.userId())));
    }

    /**
     * Replaces the caller's configuration. The request carries the complete desired state, so any
     * override it leaves out is removed.
     *
     * @param principal the authenticated caller
     * @param request   the complete configuration
     * @return {@code 200 OK} with the configuration as it now resolves
     */
    @PreAuthorize("isAuthenticated()")
    @PutMapping
    public ResponseEntity<ApiResponse<NotificationSettingsResponse>> replaceMyNotificationSettings(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody NotificationSettingsRequest request) {
        return ResponseEntity.ok(ApiResponse.success(
                notificationSettingsService.replaceMySettings(principal.userId(), request)));
    }
}
