package com.tasklean.api.domain.notification;

import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Builds the link to the settings screen that every notification carries. One place decides where
 * that screen is, so the in-app row and the push payload cannot drift apart. The email footer is
 * built by the notification service, which answers the same question from the same event, so a
 * change here needs the matching change there.
 */
@Component
public class NotificationSettingsLink {

    private final String baseUrl;

    /**
     * @param baseUrl the frontend origin links point at; any trailing slash is stripped so a link
     *                never ends up with two
     */
    public NotificationSettingsLink(@Value("${app.base-url}") String baseUrl) {
        this.baseUrl = StringUtils.trimTrailingCharacter(baseUrl, '/');
    }

    /**
     * The account's own settings screen, where an account notice and the badge both point.
     *
     * @return the absolute link
     */
    public String forAccount() {
        return baseUrl + "/app/settings/notifications";
    }

    /**
     * The settings a notification's recipient would change to stop receiving it: that group's own
     * screen, or the account screen where the group is not theirs to open any more.
     *
     * <p>Takes the event by name because a stored notification keeps one, the catalog being
     * allowed to change without a migration. An event the catalog no longer declares is linked to
     * the group, which is right for all but the two that end somebody's access.
     *
     * @param eventName the event's name, as the catalog or a stored row spells it
     * @param groupUid  the group the event belongs to, or null for an account-wide notice
     * @return the absolute link to the settings screen the recipient can actually open
     */
    public String forEvent(String eventName, String groupUid) {
        if (groupUid == null) {
            return forAccount();
        }
        boolean unreachable = NotificationEvent.find(eventName)
                .map(NotificationEvent::leavesGroupUnreachable)
                .orElse(false);
        return unreachable
                ? forAccount()
                : baseUrl + "/app/groups/" + groupUid + "/settings/notifications";
    }
}
