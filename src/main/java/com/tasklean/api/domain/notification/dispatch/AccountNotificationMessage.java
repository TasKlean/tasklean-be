package com.tasklean.api.domain.notification.dispatch;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;

import java.util.UUID;

/**
 * A raised {@code ACCOUNT} notice: who it is about, what the client may keep, and the credential
 * the email has to interpolate.
 *
 * <p>A type of its own rather than two more fields on {@link NotificationMessage}, and the split is
 * by what may be kept. The context is the storable half and goes into the in-app record; the secret
 * never does, and because a group notification has no field for one, a reset token cannot reach a
 * stored row by mistake rather than by somebody remembering not to put it there.
 *
 * @param id      the id of this one occurrence
 * @param event   the account event that happened
 * @param userUid the account it is about, which is also its only recipient
 * @param context what the notification may keep — a device name and address, or nothing at all
 * @param secret  the verification code or reset token, encrypted with the notification key; null
 *                for the thirteen notices that interpolate nothing
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AccountNotificationMessage(String id, NotificationEvent event, String userUid,
                                         NotificationContext context, String secret)
        implements RaisedNotification {

    /**
     * Stamps a newly raised account notice with its own id.
     *
     * @param event   the account event that happened
     * @param userUid the account it is about
     * @param context what the notification may keep
     * @param secret  the already-encrypted credential, or null
     * @return the message to publish
     */
    public static AccountNotificationMessage of(NotificationEvent event, String userUid,
                                                NotificationContext context, String secret) {
        return new AccountNotificationMessage(
                UUID.randomUUID().toString(), event, userUid, context, secret);
    }
}
