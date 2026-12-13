package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationChannel;
import com.tasklean.api.domain.groupmember.GroupMember;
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
    public void handOff(NotificationChannel channel, GroupMember recipient,
                        NotificationMessage message) {
        log.info("Notification due on {}: id={} event={} member={}",
                channel, message.id(), message.event().name(), recipient.getUid());
    }
}
