package com.tasklean.api.domain.notification.dispatch.wire;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.dispatch.message.PushRecipient;
import com.tasklean.api.domain.notification.dispatch.message.WebPushSubscription;

/**
 * What one push carries inside its envelope: one notification, for one device.
 *
 * <p>One subscription, not a list — the fan-out is per subscription rather than per person, so a
 * failure against one address can park on its own without taking the rest with it.
 *
 * @param recipient    who it is for, and in which language
 * @param subscription the address to send it to
 * @param context      the occurrence, as the fields the sentence is built from
 * @param settingsUrl  where the recipient turns this off, carried rather than built by the client
 *                     so one place decides where that screen is
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PushPayload(PushRecipient recipient, WebPushSubscription subscription,
                          NotificationContext context, String settingsUrl) {
}
