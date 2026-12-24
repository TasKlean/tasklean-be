package com.tasklean.api.domain.notification;

import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Where a notification's way out points. A pure function, so no mocks: the only thing worth
 * proving is that a recipient is never sent to a group screen they cannot open.
 */
class NotificationSettingsLinkTest {

    private final NotificationSettingsLink link =
            new NotificationSettingsLink("https://app.tasklean.test/");

    @Test
    void forEvent_ordinaryGroupEvent_pointsAtThatGroupsScreen() {
        assertThat(link.forEvent(NotificationEvent.TASK_ASSIGNED.name(), "grp-7"))
                .isEqualTo("https://app.tasklean.test/app/groups/grp-7/settings/notifications");
    }

    @Test
    void forEvent_groupDeleted_pointsAtTheAccountScreen() {
        // The group is gone, so its own settings screen is as unreachable as the group. The
        // notification service makes the same exception for the email footer.
        assertThat(link.forEvent(NotificationEvent.GROUP_DELETED.name(), "grp-7"))
                .isEqualTo("https://app.tasklean.test/app/settings/notifications");
    }

    @Test
    void forEvent_memberRemoved_pointsAtTheAccountScreen() {
        // The one event that deliberately reaches somebody after their membership ended, which is
        // exactly why its link must not assume they can still open the group.
        assertThat(link.forEvent(NotificationEvent.MEMBER_REMOVED.name(), "grp-7"))
                .isEqualTo("https://app.tasklean.test/app/settings/notifications");
    }

    @Test
    void forEvent_noGroup_pointsAtTheAccountScreen() {
        assertThat(link.forEvent(NotificationEvent.PASSWORD_CHANGED.name(), null))
                .isEqualTo("https://app.tasklean.test/app/settings/notifications");
    }

    @Test
    void forEvent_eventTheCatalogNoLongerHas_stillLinksToTheGroup() {
        // A stored notification outlives the catalog, so an unknown name must still resolve.
        assertThat(link.forEvent("TASK_RETIRED_IN_2029", "grp-7"))
                .isEqualTo("https://app.tasklean.test/app/groups/grp-7/settings/notifications");
    }

    @Test
    void forAccount_always_dropsATrailingSlashFromTheBase() {
        assertThat(link.forAccount()).isEqualTo("https://app.tasklean.test/app/settings/notifications");
    }
}
