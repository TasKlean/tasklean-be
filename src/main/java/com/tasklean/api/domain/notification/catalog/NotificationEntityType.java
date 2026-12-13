package com.tasklean.api.domain.notification.catalog;

/**
 * What an event is about. Groups the settings screen, so a user turns off a whole subject at once
 * rather than one event at a time. Named after {@code AuditEntityType}, which answers the same
 * question for the trail.
 */
public enum NotificationEntityType {

    TASK,
    TASK_COMPLETION,
    GROUP,
    GROUP_MEMBER,

    ACCOUNT;

    /**
     * Looks up a stored name, tolerating one the catalog no longer has. The settings tables keep a
     * name rather than a constrained value so the catalog can change without a migration, which
     * means a read has to survive finding an entity that has since been removed.
     *
     * @param name the stored name, possibly null or unknown
     * @return the matching constant, or empty if there is none
     */
    public static java.util.Optional<NotificationEntityType> find(String name) {
        if (name == null) {
            return java.util.Optional.empty();
        }
        for (NotificationEntityType candidate : values()) {
            if (candidate.name().equals(name)) {
                return java.util.Optional.of(candidate);
            }
        }
        return java.util.Optional.empty();
    }
}
