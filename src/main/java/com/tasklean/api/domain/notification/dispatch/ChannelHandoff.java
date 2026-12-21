package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationChannel;
import com.tasklean.api.domain.notification.dispatch.message.AccountEmailMessage;
import com.tasklean.api.domain.notification.dispatch.message.ChannelMessage;
import com.tasklean.api.domain.notification.dispatch.message.PushMessage;

/**
 * Where the dispatcher hands a notification once it knows which channel should carry it and who it
 * is for. The seam a broker slots into: today one adapter, later one queue per channel.
 *
 * <p>It takes a message rather than an entity because what it hands over is a wire format — an
 * entity cannot cross a queue, and a sender that had to load one could not live outside this
 * process.
 */
public interface ChannelHandoff {

    /**
     * Hands one recipient's group notification to one channel.
     *
     * @param channel the channel that should carry it
     * @param message the event, the occurrence and who it is for
     */
    void handOff(NotificationChannel channel, ChannelMessage message);

    /**
     * Hands one notification to one subscribed device.
     *
     * <p>No channel, and one subscription rather than a list: a push is addressed by device where
     * an email is addressed by person, so one recipient with three signed-in devices is three of
     * these - which is what lets a failure against one address park on its own.
     *
     * @param message the notification, the device to send it to, and who it is for
     */
    void handOff(PushMessage message);

    /**
     * Hands an account notice to the sender that renders account mail.
     *
     * <p>No channel: an account notice is email by definition, and it is the only message that may
     * carry a credential, so it goes to a queue of its own.
     *
     * @param message the notice, its subject and the credential it interpolates
     */
    void handOff(AccountEmailMessage message);
}
