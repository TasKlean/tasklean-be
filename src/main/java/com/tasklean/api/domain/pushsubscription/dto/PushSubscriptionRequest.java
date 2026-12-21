package com.tasklean.api.domain.pushsubscription.dto;

import com.tasklean.api.common.validation.FieldLimits;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * A browser's push subscription, shaped as the browser serialises it so a client can pass its own
 * {@code PushSubscription} straight through. {@code expirationTime} is accepted and ignored — no
 * push service sets it, and an expiry we cannot act on is better learnt from a failed send.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class PushSubscriptionRequest {

    @NotBlank
    @Size(min = 1, max = FieldLimits.PUSH_ENDPOINT)
    private String endpoint;

    @NotNull
    @Valid
    private Keys keys;

    /** The subscription's two keys, nested as the browser nests them. */
    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Keys {

        @NotBlank
        @Size(min = 1, max = FieldLimits.PUSH_KEY)
        private String p256dh;

        @NotBlank
        @Size(min = 1, max = FieldLimits.PUSH_KEY)
        private String auth;
    }
}
