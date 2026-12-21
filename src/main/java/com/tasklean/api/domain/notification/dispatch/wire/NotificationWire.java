package com.tasklean.api.domain.notification.dispatch.wire;

import com.tasklean.api.common.SecretCipher;
import com.tasklean.api.config.EncryptionConfig;
import com.tasklean.api.domain.notification.catalog.NotificationClass;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.dispatch.SealedMessage;
import com.tasklean.api.domain.notification.dispatch.message.AccountEmailMessage;
import com.tasklean.api.domain.notification.dispatch.message.AccountNotificationMessage;
import com.tasklean.api.domain.notification.dispatch.message.ChannelMessage;
import com.tasklean.api.domain.notification.dispatch.message.NotificationMessage;
import com.tasklean.api.domain.notification.dispatch.message.PushMessage;
import com.tasklean.api.domain.notification.dispatch.message.RaisedNotification;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The broker's wire format: the one place a message is sealed on its way out and opened on its way
 * in, and the one place the notification cipher is touched.
 *
 * <p>Everything but the occurrence's id and the event name is encrypted. The driver is retention
 * rather than the happy path - a message sits in its queue for milliseconds, but a dead-letter queue
 * has neither a consumer nor a short life, and what it would otherwise hold in the clear is an email
 * address, a device name, an address it signed in from, and every group, task and member name.
 *
 * <p>The id and the event stay outside deliberately. The id because every log line on both sides
 * carries it and a replay tool has to select a message while holding no key; the event for a
 * stronger reason still - <em>a message whose payload will not decrypt must remain nameable</em>, or
 * a wrong key leaves a dead-letter queue nobody can categorise.
 *
 * <p>It sits below the publisher port on purpose, so nothing above it knows the wire is encrypted
 * at all: the in-process transport serialises nothing and therefore encrypts nothing.
 */
@Component
@RequiredArgsConstructor
public class NotificationWire {

    // The converter's mapper, built the way NotificationTopologyConfig builds it: no modules, so a
    // type needing one would be sealed here and then be unreadable wherever it is opened.
    private static final JsonMapper WIRE_MAPPER = JsonMapper.builder().build();

    @Qualifier(EncryptionConfig.NOTIFICATION_CIPHER)
    private final SecretCipher notificationCipher;

    /**
     * Seals a raised event for the dispatcher's own queue.
     *
     * @param message the raised event, in either of its two shapes
     * @return the envelope to publish
     */
    public SealedMessage seal(RaisedNotification message) {
        // Exhaustive because RaisedNotification is sealed: a third shape cannot be added without
        // this being made to say what goes on the wire for it.
        return switch (message) {
            case NotificationMessage m ->
                    sealed(m.id(), m.event(), new NotificationPayload(m.context()));
            case AccountNotificationMessage m -> sealed(m.id(), m.event(),
                    new AccountNotificationPayload(m.userUid(), m.context(), m.secret()));
        };
    }

    /**
     * Seals one person's group notification for a channel queue.
     *
     * @param message the notification, resolved for one recipient
     * @return the envelope to publish
     */
    public SealedMessage seal(ChannelMessage message) {
        return sealed(message.id(), message.event(),
                new ChannelPayload(message.recipient(), message.context()));
    }

    /**
     * Seals one notification for one device, for the push queue.
     *
     * @param message the notification, resolved for one subscription
     * @return the envelope to publish
     */
    public SealedMessage seal(PushMessage message) {
        return sealed(message.id(), message.event(), new PushPayload(message.recipient(),
                message.subscription(), message.context(), message.settingsUrl()));
    }

    /**
     * Seals an account notice for the account-email queue.
     *
     * @param message the notice, resolved for its subject
     * @return the envelope to publish
     */
    public SealedMessage seal(AccountEmailMessage message) {
        return sealed(message.id(), message.event(),
                new AccountEmailPayload(message.recipient(), message.context(), message.secret()));
    }

    /**
     * Opens an envelope off the dispatcher's queue back into the event it was raised as.
     *
     * <p>Which shape to expect comes from the event's class, not from a Java type named on the wire:
     * with one envelope on every queue the converter's type header always names the same class, and
     * a format two languages read should not have carried a Java type in the first place.
     *
     * @param message the envelope as it came off the queue
     * @return the raised event
     * @throws IllegalStateException if the payload will not decrypt or will not parse — the message
     *                               is then retried and parked, never acknowledged
     */
    public RaisedNotification open(SealedMessage message) {
        if (message.event().getNotificationClass() == NotificationClass.ACCOUNT) {
            AccountNotificationPayload payload = opened(message, AccountNotificationPayload.class);
            return new AccountNotificationMessage(message.id(), message.event(), payload.userUid(),
                    payload.context(), payload.secret());
        }
        NotificationPayload payload = opened(message, NotificationPayload.class);
        return new NotificationMessage(message.id(), message.event(), payload.context());
    }

    private SealedMessage sealed(String id, NotificationEvent event, Object payload) {
        return new SealedMessage(id, event,
                notificationCipher.encrypt(WIRE_MAPPER.writeValueAsString(payload)));
    }

    private <T> T opened(SealedMessage message, Class<T> payloadType) {
        try {
            return WIRE_MAPPER.readValue(notificationCipher.decrypt(message.data()), payloadType);
        } catch (RuntimeException e) {
            // Names the message and the kind of failure, but neither the cause's message nor the
            // data: both can carry a fragment of the very thing being protected. The cause is not
            // chained on for the same reason.
            throw new IllegalStateException("Could not open sealed notification: id=%s event=%s %s"
                    .formatted(message.id(), message.event(), e.getClass().getSimpleName()));
        }
    }
}
