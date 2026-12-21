package com.tasklean.api.domain.device;

import com.tasklean.api.auth.jwt.AuthPrincipal;
import com.tasklean.api.common.ApiResponse;
import com.tasklean.api.domain.device.dto.MyDeviceResponse;
import com.tasklean.api.domain.device.dto.RenameDeviceRequest;
import com.tasklean.api.domain.pushsubscription.PushSubscriptionService;
import com.tasklean.api.domain.pushsubscription.dto.PushSubscriptionRequest;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * The caller's own devices: the sign-in sessions behind them (list with session state, rename,
 * per-device logout, remove) and push-notification registration. Every endpoint acts on the
 * authenticated caller, resolved from the JWT principal — a user only ever sees or changes their
 * own devices.
 */
@Tag(name = "Devices", description = "The caller's own devices: list with session state, rename, per-device logout, remove, and push-notification registration.")
@RestController
@RequestMapping("/api/devices")
@RequiredArgsConstructor
public class DeviceController {

    private final DeviceService deviceService;
    private final PushSubscriptionService pushSubscriptionService;

    /**
     * Lists the caller's devices, flagging which have a live session and which is the current one.
     *
     * @param principal the authenticated caller
     * @return {@code 200 OK} with the caller's devices
     */
    @PreAuthorize("isAuthenticated()")
    @GetMapping
    public ResponseEntity<ApiResponse<List<MyDeviceResponse>>> getMyDevices(
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(deviceService.listMyDevices(principal.userId())));
    }

    /**
     * Renames one of the caller's devices.
     *
     * @param principal the authenticated caller
     * @param uid       the device's uid
     * @param request   the new display name
     * @return {@code 200 OK} with the updated device
     */
    @PreAuthorize("isAuthenticated()")
    @PatchMapping("/{uid}")
    public ResponseEntity<ApiResponse<MyDeviceResponse>> renameDevice(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String uid,
            @Valid @RequestBody RenameDeviceRequest request) {
        return ResponseEntity.ok(ApiResponse.success(
                deviceService.renameMyDevice(principal.userId(), uid, request.getName())));
    }

    /**
     * Logs out a single device by revoking its session; the device stays listed, without a live
     * session.
     *
     * @param principal the authenticated caller
     * @param uid       the device's uid
     * @return {@code 200 OK} with a confirmation message
     */
    @PreAuthorize("isAuthenticated()")
    @PostMapping("/{uid}/logout")
    public ResponseEntity<ApiResponse<Void>> logoutDevice(
            @AuthenticationPrincipal AuthPrincipal principal, @PathVariable String uid) {
        deviceService.logoutMyDevice(principal.userId(), uid);
        return ResponseEntity.ok(ApiResponse.success("Device logged out", null));
    }

    /**
     * Removes one of the caller's devices (soft-delete) and revokes any session on it.
     *
     * @param principal the authenticated caller
     * @param uid       the device's uid
     * @return {@code 200 OK} with a confirmation message
     */
    @PreAuthorize("isAuthenticated()")
    @DeleteMapping("/{uid}")
    public ResponseEntity<ApiResponse<Void>> removeDevice(
            @AuthenticationPrincipal AuthPrincipal principal, @PathVariable String uid) {
        deviceService.deleteMyDevice(principal.userId(), uid);
        return ResponseEntity.ok(ApiResponse.success("Device removed", null));
    }

    /**
     * Removes all of the caller's devices (soft-delete) and revokes every session on the account.
     * This signs the caller out on the current device too, so the client must treat the response
     * as the end of its own session.
     *
     * @param principal the authenticated caller
     * @return {@code 200 OK} with a confirmation message
     */
    @PreAuthorize("isAuthenticated()")
    @DeleteMapping
    public ResponseEntity<ApiResponse<Void>> removeAllDevices(
            @AuthenticationPrincipal AuthPrincipal principal) {
        deviceService.deleteAllMyDevices(principal.userId());
        return ResponseEntity.ok(ApiResponse.success("All devices removed", null));
    }

    /**
     * Stores or replaces the push address for one of the caller's devices.
     *
     * <p>A PUT rather than a POST: the device names the subscription, there is only ever one, and
     * a browser re-sends the same one on every start - so repeating the call must change nothing.
     *
     * @param principal the authenticated caller
     * @param uid       the device's uid
     * @param request   the browser's subscription
     * @return {@code 200 OK}
     */
    @PreAuthorize("isAuthenticated()")
    @PutMapping("/{uid}/push-subscription")
    public ResponseEntity<ApiResponse<Void>> subscribeToPush(
            @AuthenticationPrincipal AuthPrincipal principal, @PathVariable String uid,
            @Valid @RequestBody PushSubscriptionRequest request) {
        pushSubscriptionService.subscribe(principal.userId(), uid, request);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    /**
     * Turns push off for one of the caller's devices.
     *
     * @param principal the authenticated caller
     * @param uid       the device's uid
     * @return {@code 200 OK}, whether or not an address was stored
     */
    @PreAuthorize("isAuthenticated()")
    @DeleteMapping("/{uid}/push-subscription")
    public ResponseEntity<ApiResponse<Void>> unsubscribeFromPush(
            @AuthenticationPrincipal AuthPrincipal principal, @PathVariable String uid) {
        pushSubscriptionService.unsubscribe(principal.userId(), uid);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
