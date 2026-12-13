package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;

/**
 * What a producer hands off: which event happened, and the occurrence behind it. Self-sufficient
 * on purpose - everything a consumer needs to resolve recipients and render copy is in the
 * context, so nothing here forecloses moving the consumer out of this process.
 *
 * @param event   the catalog event that happened
 * @param context the occurrence, snapshotted by the producer
 */
public record NotificationMessage(NotificationEvent event, NotificationContext context) {
}
