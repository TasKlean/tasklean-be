package com.tasklean.api.domain.pushsubscription;

import com.tasklean.api.common.ApiResponse;
import com.tasklean.api.domain.pushsubscription.dto.VapidKeyResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What a client needs before it can subscribe to push. Its own prefix rather than a path under
 * {@code /api/devices}, where a literal segment would sit beside {@code /{uid}} and read like one.
 */
@Tag(name = "Push", description = "What a client needs before it can subscribe a device to push.")
@RestController
@RequestMapping("/api/push")
public class PushController {

    private final VapidKeyResponse vapidKey;

    /**
     * @param publicKey the VAPID public key, from configuration
     */
    public PushController(@Value("${push.vapid.public-key}") String publicKey) {
        this.vapidKey = new VapidKeyResponse(publicKey);
    }

    /**
     * Returns the VAPID public key a browser subscribes with.
     *
     * <p>Authenticated rather than public, though the key is not a secret: subscribing needs a
     * session anyway, so requiring one adds no public route to defend.
     *
     * @return {@code 200 OK} with the public key
     */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/vapid-key")
    public ResponseEntity<ApiResponse<VapidKeyResponse>> getVapidPublicKey() {
        return ResponseEntity.ok(ApiResponse.success(vapidKey));
    }
}
