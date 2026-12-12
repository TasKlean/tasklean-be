package com.tasklean.api.domain.notificationsettings;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/**
 * Everything an account has deliberately said about notifications, as stored in
 * {@code user_settings.notifications}. Only choices appear: an absent key means the level beneath
 * decides, and an empty document reads exactly as {@code NotificationEvent} declares.
 *
 * <p>The nesting is the precedence - event beats entity beats channel - so no constraint is
 * needed to stop one choice claiming two levels at once.
 *
 * @param channels what the account said about a whole channel
 * @param entities what it said per subject, keyed by {@code NotificationEntityType} name
 * @param events   what it said per event, keyed by {@code NotificationEvent} name
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record NotificationOverrides(
        ChannelOverride channels,
        Map<String, ChannelOverride> entities,
        Map<String, ChannelOverride> events) {

    // Keys are names rather than enums on purpose: the catalog is meant to grow and shrink, and a
    // document holding an event it has since dropped must still read.

    /**
     * What the account said about one event, ignoring broader levels.
     *
     * @param eventName the event's name
     * @return the override, or null if nothing was said about that event
     */
    public ChannelOverride forEvent(String eventName) {
        return events == null ? null : events.get(eventName);
    }

    /**
     * What the account said about one subject, ignoring broader and narrower levels.
     *
     * @param entityName the entity type's name
     * @return the override, or null if nothing was said about that subject
     */
    public ChannelOverride forEntity(String entityName) {
        return entities == null ? null : entities.get(entityName);
    }

    /**
     * What the account said about a whole channel.
     *
     * @return the channel-level override, never null
     */
    public ChannelOverride forChannel() {
        return channels == null ? ChannelOverride.none() : channels;
    }

    /**
     * Whether this document is worth storing.
     *
     * @return true if nothing is set at any level
     */
    // Jackson reads an is-prefixed method as a property, so without this the stored document
    // picks up an "empty" key of its own.
    @JsonIgnore
    public boolean isEmpty() {
        return (channels == null || channels.isEmpty())
                && (entities == null || entities.isEmpty())
                && (events == null || events.isEmpty());
    }
}
