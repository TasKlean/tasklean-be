package com.tasklean.api.domain.notification.dispatch.wire;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.tasklean.api.domain.notification.catalog.NotificationContext;

/**
 * What a raised group event carries inside its envelope.
 *
 * @param context the occurrence, as the fields the sentence is built from
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record NotificationPayload(NotificationContext context) {
}
