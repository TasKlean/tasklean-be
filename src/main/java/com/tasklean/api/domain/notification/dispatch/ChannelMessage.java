package com.tasklean.api.domain.notification.dispatch;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;

/**
 * One group notification, resolved for one person on one channel — what a sender receives and all
 * it receives. Self-sufficient on purpose: a sender needs no database, so it can live in another
 * process and in another language.
 *
 * @param id        the id of the occurrence this came from, so one notification stays traceable
 *                  from raise to send
 * @param event     the event that happened, which is what a renderer branches on
 * @param recipient who to deliver to, and in which language
 * @param context   the occurrence, as the fields the sentence is built from
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChannelMessage(String id, NotificationEvent event, NotificationRecipient recipient,
                             NotificationContext context) {

    /**
     * Resolves one raised event for one recipient.
     *
     * @param message   the raised event
     * @param recipient who it is for
     * @return the message to hand to that recipient's channel
     */
    public static ChannelMessage of(RaisedNotification message, NotificationRecipient recipient) {
        return new ChannelMessage(
                message.id(), message.event(), recipient, message.context());
    }
}
