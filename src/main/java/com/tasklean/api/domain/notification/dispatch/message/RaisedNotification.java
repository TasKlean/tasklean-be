package com.tasklean.api.domain.notification.dispatch.message;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;

/**
 * One raised event on its way to the dispatcher, in whichever of the two shapes it has.
 *
 * <p>Sealed so the dispatcher's two paths are exhaustive at compile time: a third shape cannot be
 * added without every place that reads one being made to say what it does with it.
 */
public sealed interface RaisedNotification
        permits NotificationMessage, AccountNotificationMessage {

    /**
     * @return the id of this one occurrence, which is what makes a redelivery recognisable
     */
    String id();

    /**
     * @return the event that happened
     */
    NotificationEvent event();

    /**
     * @return the occurrence, as the fields the client will render from
     */
    NotificationContext context();
}
