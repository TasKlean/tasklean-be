package com.tasklean.api.domain.notification.dispatch.transport;

import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.retry.RejectAndDontRequeueRecoverer;
import org.springframework.amqp.support.converter.DefaultJacksonJavaTypeMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Says so when a notification has been retried as often as it will be and is about to be parked on
 * a dead-letter queue.
 *
 * <p>Nothing else watches those queues — health exposes no details and no metrics are scraped — so
 * without this a notification that failed for good is lost in silence. Deliberately a log line and
 * not a health indicator: one stuck message would mark the whole application unhealthy, which some
 * hosts answer with a restart loop.
 *
 * <p>Replaces the container's default recoverer and still rejects the message afterwards, so it is
 * genuinely parked and can be inspected or replayed rather than consumed away by the thing
 * reporting it.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "notifications.transport", havingValue = "amqp", matchIfMissing = true)
public class ParkedNotificationLogger extends RejectAndDontRequeueRecoverer {

    @Override
    public void recover(Message message, Throwable cause) {
        // Never the body: it carries names, and on the account queue a credential. The id and the
        // type are enough to find the message itself on its dead-letter queue.
        log.error("Notification parked after its retries: queue={} id={} type={} cause={}: {}",
                message.getMessageProperties().getConsumerQueue(),
                message.getMessageProperties().getMessageId(),
                // The same mapper the converter is configured with, so the header name agrees.
                message.getMessageProperties().getHeader(
                        DefaultJacksonJavaTypeMapper.DEFAULT_CLASSID_FIELD_NAME),
                cause == null ? "unknown" : cause.getClass().getSimpleName(),
                cause == null ? "no cause given" : cause.getMessage());
        super.recover(message, cause);
    }
}
