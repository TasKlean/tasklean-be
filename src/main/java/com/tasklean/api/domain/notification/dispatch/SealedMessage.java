package com.tasklean.api.domain.notification.dispatch;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;

/**
 * One message as the broker holds it: which occurrence it belongs to, what happened, and everything
 * else sealed. The only shape that crosses a queue, on all four of them.
 *
 * @param id    the occurrence, so one notification stays traceable from raise to send
 * @param event what happened, which is what picks the payload shape and the template
 * @param data  the payload, serialised and encrypted under the notification key
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SealedMessage(String id, NotificationEvent event, String data) {
}
