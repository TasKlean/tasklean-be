package com.tasklean.api.domain.notification.dispatch.transport;

import com.tasklean.api.domain.notification.catalog.NotificationChannel;
import com.tasklean.api.domain.notification.dispatch.ChannelHandoff;
import com.tasklean.api.domain.notification.dispatch.NotificationQueues;
import com.tasklean.api.domain.notification.dispatch.SealedMessage;
import com.tasklean.api.domain.notification.dispatch.message.AccountEmailMessage;
import com.tasklean.api.domain.notification.dispatch.message.ChannelMessage;
import com.tasklean.api.domain.notification.dispatch.message.PushMessage;
import com.tasklean.api.domain.notification.dispatch.wire.NotificationWire;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Puts a resolved notification on the queue its channel reads, sealed. The last thing this process
 * does with a notification: from here a sender in another process and another language takes over.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "notifications.transport", havingValue = "amqp", matchIfMissing = true)
public class AmqpChannelHandoff implements ChannelHandoff {

    private final RabbitTemplate rabbitTemplate;
    private final NotificationWire notificationWire;

    @Override
    public void handOff(NotificationChannel channel, ChannelMessage message) {
        publish(queueOf(channel), notificationWire.seal(message), message.id());
    }

    @Override
    public void handOff(PushMessage message) {
        // The id names the send rather than the occurrence: one notification fans out to every
        // signed-in device, so the occurrence's id alone could not say which copy parked.
        publish(NotificationQueues.PUSH, notificationWire.seal(message), message.sendId());
    }

    @Override
    public void handOff(AccountEmailMessage message) {
        // Its own queue, because this is the only message that may carry a credential.
        publish(NotificationQueues.ACCOUNT_EMAIL, notificationWire.seal(message), message.id());
    }

    private static String queueOf(NotificationChannel channel) {
        return switch (channel) {
            case EMAIL -> NotificationQueues.TRANSACTIONAL_EMAIL;
            case PUSH -> NotificationQueues.PUSH;
        };
    }

    /**
     * Deliberately lets a failure out rather than logging it. The in-app record was written in this
     * same transaction, so a rollback undoes it and the retry redoes both - no duplicate row, and
     * no notification quietly ending here. Publishing is the last thing the dispatch does, which is
     * what keeps that window to the one case the broker takes a message and loses it.
     */
    private void publish(String queue, SealedMessage sealed, String id) {
        rabbitTemplate.convertAndSend(NotificationQueues.EXCHANGE, queue, sealed, outbound -> {
            outbound.getMessageProperties().setDeliveryMode(MessageDeliveryMode.PERSISTENT);
            outbound.getMessageProperties().setMessageId(id);
            return outbound;
        });
        log.debug("Notification handed off: id={} queue={}", id, queue);
    }
}
