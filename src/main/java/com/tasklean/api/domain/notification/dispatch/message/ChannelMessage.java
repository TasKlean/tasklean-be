package com.tasklean.api.domain.notification.dispatch.message;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;

/**
 * One group notification, resolved for one person on one channel — what a sender receives and all
 * it receives. Self-sufficient on purpose: a sender needs no database, so it can live in another
 * process and in another language.
 *
 * <p>An in-process shape: on the wire it becomes a {@link com.tasklean.api.domain.notification.dispatch.SealedMessage SealedMessage} carrying a
 * {@link com.tasklean.api.domain.notification.dispatch.wire.ChannelPayload ChannelPayload}.
 *
 * @param id        the id of the occurrence this came from, so one notification stays traceable
 *                  from raise to send
 * @param event     the event that happened, which is what a renderer branches on
 * @param recipient who to deliver to, and in which language
 * @param context   the occurrence, as the fields the sentence is built from
 */
public record ChannelMessage(String id, NotificationEvent event, NotificationRecipient recipient,
                             NotificationContext context) {

    /**
     * Resolves one raised event for one recipient.
     *
     * @param message   the raised event
     * @param recipient who it is for
     * @return the message to hand to that recipient's channel
     */
    public static ChannelMessage of(RaisedNotification message, NotificationRecipient recipient,
                                    NotificationContext context) {
        return new ChannelMessage(message.id(), message.event(), recipient, context);
    }
}
