package com.tasklean.api.domain.notification.dispatch;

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
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "notifications.transport", havingValue = "amqp", matchIfMissing = true)
public class NotificationEventListener {

    private final NotificationDispatcher notificationDispatcher;

    /**
     * Dispatches one message from the queue.
     *
     * <p>Transactional, so the in-app records of one event commit together or not at all. A thrown
     * exception is retried a bounded number of times and the message is then parked on the queue's
     * dead-letter queue rather than requeued for ever.
     *
     * @param message the raised event
     */
    @Transactional
    @RabbitListener(queues = NotificationQueues.EVENTS)
    public void onNotification(NotificationMessage message) {
        log.debug("Notification received: id={} event={}", message.id(), message.event().name());
        notificationDispatcher.dispatch(message);
    }
}
