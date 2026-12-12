package com.tasklean.api.domain.notificationsettings;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What one person keeps for one group, as stored in {@code group_member_settings.notifications}.
 * Today that is only the events they have silenced there; it is a document so the next
 * per-membership preference is a sibling key rather than a migration.
 *
 * <p>A list of silences, never a map of flags: a group choice can only ever narrow what the
 * account allows, and that is a property of this shape rather than a rule in code.
 *
 * @param muted the names of events silenced in this group
 */
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record MemberNotificationSettings(List<String> muted) {

    /**
     * Builds a document from the events to silence, dropping repeats.
     *
     * @param eventNames the event names, possibly null or holding duplicates
     * @return the document, or null when nothing is silenced and there is nothing to store
     */
    public static MemberNotificationSettings of(Collection<String> eventNames) {
        if (eventNames == null || eventNames.isEmpty()) {
            return null;
        }
        return new MemberNotificationSettings(List.copyOf(new LinkedHashSet<>(eventNames)));
    }

    /**
     * The silenced events as a set, for a membership-free lookup.
     *
     * @return the names, empty rather than null when nothing is silenced
     */
    public Set<String> mutedEvents() {
        return muted == null ? Set.of() : new LinkedHashSet<>(muted);
    }
}
