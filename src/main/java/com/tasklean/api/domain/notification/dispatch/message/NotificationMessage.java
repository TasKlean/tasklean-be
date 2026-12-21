package com.tasklean.api.domain.notification.dispatch.message;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;

import java.util.UUID;

/**
 * One raised group event on its way to delivery: what happened, the occurrence, and an id for that
 * one occurrence. An account notice is {@link AccountNotificationMessage} instead.
 *
 * <p>The id is what makes a redelivery recognisable. Two assignments of the same task to the same
 * person are otherwise identical, so without it a repeat from the broker cannot be told apart from
 * somebody really doing it twice. Nothing uses it to suppress a duplicate yet - that is accepted,
 * and recorded against N38 - but it is carried from the start because it is part of the wire
 * format, and it makes one notification traceable from raise to hand-off in the logs.
 *
 * <p>An in-process shape, not a wire one: what crosses a queue is a {@link com.tasklean.api.domain.notification.dispatch.SealedMessage SealedMessage} carrying
 * a {@link com.tasklean.api.domain.notification.dispatch.wire.NotificationPayload NotificationPayload}, so nothing here is ever serialised.
 */
public record NotificationMessage(String id, NotificationEvent event, NotificationContext context)
        implements RaisedNotification {

    /**
     * Stamps a newly raised event with its own id.
     *
     * @param event   the event that happened
     * @param context the occurrence
     * @return the message to publish
     */
    public static NotificationMessage of(NotificationEvent event, NotificationContext context) {
        return new NotificationMessage(UUID.randomUUID().toString(), event, context);
    }
}
