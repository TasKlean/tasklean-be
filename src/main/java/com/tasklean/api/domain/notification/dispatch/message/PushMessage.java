package com.tasklean.api.domain.notification.dispatch.message;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;

/**
 * One group notification resolved for one subscribed device — what the push sender receives.
 *
 * <p>Separate from {@link ChannelMessage} because a push is addressed by subscription where an
 * email is addressed by person: one recipient with three signed-in devices is three of these and
 * one of those.
 *
 * <p>An in-process shape: on the wire it becomes a {@link com.tasklean.api.domain.notification.dispatch.SealedMessage SealedMessage} carrying a
 * {@link com.tasklean.api.domain.notification.dispatch.wire.PushPayload PushPayload}.
 *
 * @param id           the id of the occurrence this came from, shared by every device it reaches
 * @param event        what happened
 * @param recipient    who it is for, and in which language
 * @param subscription the device address to send it to
 * @param context      the occurrence, snapshotted when it was raised
 * @param settingsUrl  where the recipient turns this off - the one tap out that push being on by
 *                     default rests on
 */
public record PushMessage(String id, NotificationEvent event, PushRecipient recipient,
                          WebPushSubscription subscription, NotificationContext context,
                          String settingsUrl) {

    /**
     * Resolves one raised group event for one of a recipient's subscribed devices.
     *
     * @param message      the notification, already resolved for this person
     * @param subscription the device address this copy is for
     * @param settingsUrl  where the recipient turns this off
     * @return the message to hand to the push sender
     */
    public static PushMessage of(ChannelMessage message, WebPushSubscription subscription,
                                 String settingsUrl) {
        NotificationRecipient person = message.recipient();
        return new PushMessage(message.id(), message.event(),
                new PushRecipient(person.userUid(), person.memberUid(), person.locale(),
                        person.timeZone()),
                subscription, message.context(), settingsUrl);
    }

    /**
     * Identifies one send rather than one occurrence: a notification reaches every signed-in device,
     * so the id alone cannot say which copy a log line or a parked message belongs to.
     *
     * @return the occurrence's id qualified by the subscription this copy went to
     */
    public String sendId() {
        return id + ":" + subscription.uid();
    }
}
