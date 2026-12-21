package com.tasklean.api.domain.notification.dispatch.transport;

import com.tasklean.api.domain.notification.dispatch.NotificationDispatcher;
import com.tasklean.api.domain.notification.dispatch.NotificationQueues;
import com.tasklean.api.domain.notification.dispatch.SealedMessage;
import com.tasklean.api.domain.notification.dispatch.wire.NotificationWire;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Takes raised events off the broker and gives them to the dispatcher.
 *
 * <p>A thin seam on purpose: the dispatcher knows nothing about a broker, so it stays the same
 * class whether it is driven from a queue or called directly in a process with no broker at all.
 *
 * <p>One handler, not one per shape: every queue carries the same envelope now, so the converter's
 * type header always names the same class and the shape has to come from the event instead. That is
 * {@link NotificationWire}'s job, which is also where a payload that will not open fails.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "notifications.transport", havingValue = "amqp", matchIfMissing = true)
public class NotificationEventListener {

    private final NotificationDispatcher notificationDispatcher;
    private final NotificationWire notificationWire;

    /**
     * Opens one envelope off the queue and dispatches what was inside it.
     *
     * <p>Transactional, so the in-app records of one event commit together or not at all. A thrown
     * exception is retried a bounded number of times and the message is then parked on the queue's
     * dead-letter queue rather than requeued for ever — which covers a payload that will not open
     * as much as a dispatch that fails.
     *
     * @param message the sealed envelope
     */
    @Transactional
    @RabbitListener(queues = NotificationQueues.EVENTS)
    public void onNotification(SealedMessage message) {
        log.debug("Notification received: id={} event={}", message.id(), message.event().name());
        notificationDispatcher.dispatch(notificationWire.open(message));
    }
}
