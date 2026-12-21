package com.tasklean.api.domain.notification.dispatch.wire;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.dispatch.message.NotificationRecipient;

/**
 * What an account notice carries inside its envelope once it is resolved for its subject.
 *
 * @param recipient the subject's address and language
 * @param context   what the template may show — a device name and address, or nothing
 * @param secret    the verification code or reset token in the clear; null where the template
 *                  interpolates nothing
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AccountEmailPayload(NotificationRecipient recipient, NotificationContext context,
                                  String secret) {
}
