package com.tasklean.api.domain.notification.dispatch.transport;

import com.tasklean.api.domain.notification.catalog.NotificationChannel;
import com.tasklean.api.domain.notification.dispatch.ChannelHandoff;
import com.tasklean.api.domain.notification.dispatch.message.AccountEmailMessage;
import com.tasklean.api.domain.notification.dispatch.message.ChannelMessage;
import com.tasklean.api.domain.notification.dispatch.message.PushMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * The hand-off for a process with no broker: it records that a notification was due on a channel
 * and goes no further. Paired with {@code notifications.transport=inprocess}, like the publisher.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "notifications.transport", havingValue = "inprocess")
public class LoggingChannelHandoff implements ChannelHandoff {

    @Override
    public void handOff(NotificationChannel channel, ChannelMessage message) {
        log.info("Notification due on {}: id={} event={} member={}",
                channel, message.id(), message.event().name(), message.recipient().memberUid());
    }

    @Override
    public void handOff(PushMessage message) {
        // Never the endpoint or either key: the endpoint alone is enough to send to a device.
        log.info("Notification due on PUSH: id={} event={} member={} subscription={}",
                message.id(), message.event().name(), message.recipient().memberUid(),
                message.subscription().uid());
    }

    @Override
    public void handOff(AccountEmailMessage message) {
        // The secret is never logged. It is in the clear here - the envelope that protects it is
        // the wire's business, and this adapter never reaches one.
        log.info("Account notice due on EMAIL: id={} event={} user={}",
                message.id(), message.event().name(), message.recipient().userUid());
    }
}
