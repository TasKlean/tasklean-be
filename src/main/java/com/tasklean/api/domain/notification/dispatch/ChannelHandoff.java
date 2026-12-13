package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationChannel;
import com.tasklean.api.domain.groupmember.GroupMember;

/**
 * Where the dispatcher hands a notification once it knows which channel should carry it for one
 * person. The seam a broker slots into: today one adapter, later one queue per channel.
 */
public interface ChannelHandoff {

    /**
     * Hands one recipient's notification to one channel.
     *
     * @param channel   the channel that should carry it
     * @param recipient the membership it is going to
     * @param message   the event and its occurrence
     */
    void handOff(NotificationChannel channel, GroupMember recipient, NotificationMessage message);
}
