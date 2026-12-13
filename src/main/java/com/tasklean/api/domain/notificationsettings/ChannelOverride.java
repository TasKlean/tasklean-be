package com.tasklean.api.domain.notificationsettings;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.tasklean.api.domain.notification.catalog.NotificationChannel;

/**
 * One deliberate choice per channel. A null flag is not "off" but "nothing said here", so the
 * level beneath it decides. The same shape is stored inside the settings document and published
 * to the client, so one pair of Jackson annotations serves both.
 *
 * @param email what the user said about email, or null if they said nothing
 * @param push  what they said about push, or null if they said nothing
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ChannelOverride(Boolean email, Boolean push) {

    /**
     * Nothing chosen at this level.
     *
     * @return an override with both flags unset
     */
    public static ChannelOverride none() {
        return new ChannelOverride(null, null);
    }

    /**
     * What the user said about one channel.
     *
     * @param channel the channel to read
     * @return the flag, or null if nothing was said about it
     */
    public Boolean flag(NotificationChannel channel) {
        return channel == NotificationChannel.EMAIL ? email : push;
    }

    /**
     * Whether this override says anything at all.
     *
     * @return true if neither flag is set
     */
    @JsonIgnore
    public boolean isEmpty() {
        return email == null && push == null;
    }
}
