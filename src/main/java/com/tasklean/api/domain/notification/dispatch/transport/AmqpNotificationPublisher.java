package com.tasklean.api.domain.notification.dispatch.transport;

import com.tasklean.api.domain.notification.dispatch.NotificationPublisher;
import com.tasklean.api.domain.notification.dispatch.NotificationQueues;
import com.tasklean.api.domain.notification.dispatch.message.RaisedNotification;
import com.tasklean.api.domain.notification.dispatch.wire.NotificationWire;

import com.tasklean.api.common.ErrorMessages;
import com.tasklean.api.common.exception.NotificationHandoffException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Hands a raised notification to the broker, sealed. Once the broker has it, delivery is its problem
 * rather than the request's.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "notifications.transport", havingValue = "amqp", matchIfMissing = true)
public class AmqpNotificationPublisher implements NotificationPublisher {

    private final RabbitTemplate rabbitTemplate;
    private final NotificationWire notificationWire;
    private final Duration confirmTimeout;

    /**
     * Wires the template and registers the callback for a message the broker could not route.
     *
     * @param rabbitTemplate   the template, already configured mandatory with correlated confirms
     * @param notificationWire seals the message, this being the adapter that puts it on a wire
     * @param confirmTimeout   how long to wait for the broker to confirm an essential message
     */
    public AmqpNotificationPublisher(RabbitTemplate rabbitTemplate,
                                     NotificationWire notificationWire,
                                     @Value("${notifications.confirm-timeout:5s}")
                                     Duration confirmTimeout) {
        this.rabbitTemplate = rabbitTemplate;
        this.notificationWire = notificationWire;
        this.confirmTimeout = confirmTimeout;
        // A routing key matching no queue is a wiring mistake, and a broker that drops such a
        // message in silence hides it until somebody notices notifications missing.
        this.rabbitTemplate.setReturnsCallback(returned ->
                log.error("Notification unroutable, returned by the broker: exchange={} key={} reply={}",
                        returned.getExchange(), returned.getRoutingKey(), returned.getReplyText()));
    }

    @Override
    public void publish(RaisedNotification message) {
        if (!message.event().isFailsRequest()) {
            send(message, null);
            return;
        }
        // Somebody is waiting on this one, so the request may not report success until the broker
        // has taken the message. Unconfirmed, the caller retries and the domain change rolls back.
        CorrelationData correlation = new CorrelationData(message.id());
        try {
            send(message, correlation);
        } catch (AmqpException e) {
            // An unreachable broker is the likeliest failure of all, and left unwrapped it carried
            // none of this policy: the request answered 500 with a generic message instead of the
            // 503 that tells the caller to try again.
            throw refused(message, "the broker could not be reached", e);
        }
        awaitConfirm(message, correlation);
    }

    private void send(RaisedNotification message, CorrelationData correlation) {
        rabbitTemplate.convertAndSend(NotificationQueues.EXCHANGE, NotificationQueues.EVENTS,
                notificationWire.seal(message),
                outbound -> {
                    // Persistent, so a broker restart does not take the queue's contents with it.
                    outbound.getMessageProperties()
                            .setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                    outbound.getMessageProperties().setMessageId(message.id());
                    return outbound;
                },
                correlation);
    }

    private void awaitConfirm(RaisedNotification message, CorrelationData correlation) {
        try {
            CorrelationData.Confirm confirm = correlation.getFuture()
                    .get(confirmTimeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!confirm.ack()) {
                throw refused(message, "the broker refused it: " + confirm.reason(), null);
            }
            // A confirm says the broker has the message, not that it reached a queue. An unroutable
            // one is returned first and then acked, so the return has to be checked as well.
            if (correlation.getReturned() != null) {
                throw refused(message, "it matched no queue on " + NotificationQueues.EXCHANGE, null);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw refused(message, "the wait was interrupted", e);
        } catch (NotificationHandoffException e) {
            throw e;
        } catch (Exception e) {
            throw refused(message, "it was not confirmed within " + confirmTimeout, e);
        }
    }

    /**
     * Logs why the hand-off failed and builds the exception the caller gets.
     *
     * @param message the notification the broker would not take
     * @param reason  why, for the log only
     * @param cause   the underlying failure, or null
     * @return the exception to throw
     */
    private NotificationHandoffException refused(RaisedNotification message, String reason,
                                                 Exception cause) {
        // The reason names the broker and its queues, so it goes to the log. The caller gets one
        // fixed message, since a code must never carry two and none of this is theirs to act on.
        log.warn("Notification hand-off failed, {}: id={} event={}",
                reason, message.id(), message.event());
        return new NotificationHandoffException(ErrorMessages.NOTIFICATION_HANDOFF_FAILED, cause);
    }
}
