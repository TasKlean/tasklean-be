package com.tasklean.api.domain.notification.dispatch.wire;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.tasklean.api.domain.notification.catalog.NotificationContext;

/**
 * What a raised account notice carries inside its envelope.
 *
 * @param userUid the account it is about, which is also its only recipient
 * @param context what the notice may keep — a device name and address, or nothing
 * @param secret  the verification code or reset token in the clear; null for a notice that
 *                interpolates nothing
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AccountNotificationPayload(String userUid, NotificationContext context,
                                         String secret) {
}
