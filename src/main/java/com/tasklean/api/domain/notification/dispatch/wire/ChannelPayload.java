package com.tasklean.api.domain.notification.dispatch.wire;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.dispatch.message.NotificationRecipient;

/**
 * What one person's group notification carries inside its envelope. The channel is the queue it
 * arrived on, so it is not repeated here.
 *
 * @param recipient who to deliver to, and in which language
 * @param context   the occurrence, as the fields the sentence is built from
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChannelPayload(NotificationRecipient recipient, NotificationContext context) {
}
