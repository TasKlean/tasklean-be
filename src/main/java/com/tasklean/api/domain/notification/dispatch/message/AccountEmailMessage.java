package com.tasklean.api.domain.notification.dispatch.message;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;

/**
 * One account notice, resolved for its subject — what the account-email sender receives.
 *
 * <p>Separate from {@link ChannelMessage} because only this one carries a credential, and only the
 * queue it goes to is read by something that has a template to interpolate one into.
 *
 * <p>An in-process shape: on the wire it becomes a {@link com.tasklean.api.domain.notification.dispatch.SealedMessage SealedMessage} carrying an
 * {@link com.tasklean.api.domain.notification.dispatch.wire.AccountEmailPayload AccountEmailPayload}.
 *
 * @param id        the id of the occurrence this came from
 * @param event     the account event, which is what picks the template
 * @param recipient the subject's address and language
 * @param context   what the template may show — a device name and address, or nothing
 * @param secret    the verification code or reset token, in the clear until the wire seals the
 *                  payload around it; null where the template interpolates nothing
 */
public record AccountEmailMessage(String id, NotificationEvent event,
                                  NotificationRecipient recipient, NotificationContext context,
                                  String secret) {

    /**
     * Resolves one raised account notice for its subject.
     *
     * @param message   the raised notice
     * @param recipient the subject
     * @return the message to hand to the account-email sender
     */
    public static AccountEmailMessage of(AccountNotificationMessage message,
                                         NotificationRecipient recipient,
                                         NotificationContext context) {
        return new AccountEmailMessage(message.id(), message.event(), recipient, context,
                message.secret());
    }
}
