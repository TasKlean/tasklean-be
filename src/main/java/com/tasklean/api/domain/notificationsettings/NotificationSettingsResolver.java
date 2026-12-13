package com.tasklean.api.domain.notificationsettings;

import com.tasklean.api.domain.notification.catalog.NotificationChannel;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * Decides whether one event reaches one person on one channel. A pure function of the account's
 * document, the group's silences and what the catalog declares - it reads nothing and holds
 * nothing, so every rule it encodes is provable without a database or a mock.
 */
@Component
public class NotificationSettingsResolver {

    /**
     * Whether this event should go out on this channel for one person in one group.
     *
     * @param event       the event being raised
     * @param channel     the channel being considered
     * @param overrides   the account's deliberate choices, null when it has never saved any
     * @param mutedEvents the event names silenced in this group, empty when none are
     * @return true if the channel should carry it
     */
    public boolean isEnabled(NotificationEvent event, NotificationChannel channel,
                             NotificationOverrides overrides, Set<String> mutedEvents) {
        // Eligibility first, and before the configurability shortcut: a channel the event has no
        // template for is not carrying it, whether or not a user could have said so.
        if (!event.getEligibleChannels().contains(channel)) {
            return false;
        }
        if (!event.isConfigurable()) {
            return true;
        }
        // A group choice only ever narrows, so it is answered before the account is consulted.
        if (mutedEvents != null && mutedEvents.contains(event.name())) {
            return false;
        }
        return accountAllows(event, channel, overrides);
    }

    // Most specific wins. The document's nesting is the precedence, so this walks it rather than
    // deriving a level from a row's shape.
    private boolean accountAllows(NotificationEvent event, NotificationChannel channel,
                                  NotificationOverrides overrides) {
        if (overrides != null) {
            Boolean atEvent = flag(overrides.forEvent(event.name()), channel);
            if (atEvent != null) {
                return atEvent;
            }
            Boolean atEntity = flag(overrides.forEntity(event.getEntity().name()), channel);
            if (atEntity != null) {
                return atEntity;
            }
            Boolean atChannel = flag(overrides.forChannel(), channel);
            if (atChannel != null) {
                return atChannel;
            }
        }
        return event.getDefaultChannels().contains(channel);
    }

    private Boolean flag(ChannelOverride override, NotificationChannel channel) {
        return override == null ? null : override.flag(channel);
    }
}
