package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.dispatch.message.RaisedNotification;

/**
 * The hand-off as a producer sees it. One method, so a domain service never knows whether the
 * message goes to a queue or straight to a dispatcher in this process - the same port-and-adapter
 * seam as {@code ObjectStorage} and {@code TwoFactorProvider}.
 */
public interface NotificationPublisher {

    /**
     * Hands a raised event off for delivery.
     *
     * @param message the event and its occurrence, in either of its two shapes
     */
    void publish(RaisedNotification message);
}
