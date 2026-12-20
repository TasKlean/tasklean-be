package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationChannel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * The hand-off until a channel has a sender: it records that a notification was due on a channel
 * and goes no further. Keeps the dispatcher complete and provable before email and push exist.
 */
@Slf4j
@Component
public class LoggingChannelHandoff implements ChannelHandoff {

    @Override
    public void handOff(NotificationChannel channel, ChannelMessage message) {
        log.info("Notification due on {}: id={} event={} member={}",
                channel, message.id(), message.event().name(), message.recipient().memberUid());
    }

    @Override
    public void handOff(AccountEmailMessage message) {
        // The secret is never logged. It is in the clear here - the envelope that protects it is
        // the wire's business, and this adapter never reaches one.
        log.info("Account notice due on EMAIL: id={} event={} user={}",
                message.id(), message.event().name(), message.recipient().userUid());
    }
}
