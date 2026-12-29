package com.tasklean.api.domain.group;

import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.dispatch.NotificationHandoff;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * What every group and membership notification carries: the group it is about, who caused it, and
 * the member it happened to.
 *
 * <p>Its own component for the same reason {@code TaskNotifications} is - three services raise these
 * ten events and all of them need the same snapshot. It takes resolved memberships rather than
 * reading the security context, so it is provable without one and usable from a job.
 */
@Component
@RequiredArgsConstructor
public class GroupNotifications {

    // Not every editable field is news: a rename changes what every member calls the place, the
    // photo is what they see, and the zone moves when a reminder lands. A description moves quietly.
    private static final Set<String> NOTIFIABLE_FIELDS = Set.of("name", "photoUid", "timeZone");

    private final NotificationHandoff notificationHandoff;

    /**
     * Tells the group it was renamed or re-pictured. An edit that moved neither raises nothing.
     *
     * @param group         the group, as it was saved
     * @param actor         whoever edited it
     * @param changedFields every field the edit moved, by its request-DTO name
     */
    public void groupUpdated(Group group, GroupMember actor, List<String> changedFields) {
        List<String> worthTelling = changedFields.stream().filter(NOTIFIABLE_FIELDS::contains)
                .toList();
        if (worthTelling.isEmpty()) {
            return;
        }
        notificationHandoff.raiseGroupNotification(NotificationEvent.GROUP_UPDATED,
                context(group, actor).changedFields(worthTelling).build());
    }

    /**
     * Tells the group's admins that the invite code was replaced, so the old one has stopped
     * working and anybody still holding it will be turned away.
     *
     * @param group the group, as it was saved
     * @param actor whoever rotated it
     */
    public void inviteCodeRotated(Group group, GroupMember actor) {
        notificationHandoff.raiseGroupNotification(NotificationEvent.INVITE_CODE_ROTATED,
                context(group, actor).build());
    }

    /**
     * Tells everybody the group is gone. Raised while the memberships are still active, which is
     * what gives the notification a roster to resolve against.
     *
     * @param group the group being deleted
     * @param actor whoever deleted it
     */
    public void groupDeleted(Group group, GroupMember actor) {
        notificationHandoff.raiseGroupNotification(NotificationEvent.GROUP_DELETED,
                context(group, actor).build());
    }

    /**
     * Tells the group somebody let themselves in with the invite code. The joiner is both the actor
     * and the subject, so they hear nothing themselves.
     *
     * @param joiner the new membership
     */
    public void memberJoined(GroupMember joiner) {
        raiseAbout(NotificationEvent.MEMBER_JOINED, joiner, joiner);
    }

    /**
     * Tells somebody they were added to a group they did not ask to join, and tells the group.
     *
     * @param member the new membership
     * @param actor  the admin who added them
     */
    public void memberAdded(GroupMember member, GroupMember actor) {
        raiseAbout(NotificationEvent.MEMBER_ADDED, member, actor);
    }

    /**
     * Tells somebody they were let back in on the membership they left behind, and tells the group.
     *
     * @param member the revived membership
     * @param actor  whoever readmitted them, who is the member themselves when they used a code
     */
    public void memberReadmitted(GroupMember member, GroupMember actor) {
        raiseAbout(NotificationEvent.MEMBER_READMITTED, member, actor);
    }

    /**
     * Tells the group somebody left of their own accord.
     *
     * @param member the membership that ended, whose own holder chose to end it
     */
    public void memberLeft(GroupMember member) {
        raiseAbout(NotificationEvent.MEMBER_LEFT, member, member);
    }

    /**
     * Tells somebody they were removed, and tells the group.
     *
     * @param member the membership that ended
     * @param actor  the admin who ended it
     */
    public void memberRemoved(GroupMember member, GroupMember actor) {
        raiseAbout(NotificationEvent.MEMBER_REMOVED, member, actor);
    }

    /**
     * Tells somebody their role in the group changed. Only they hear it - a promotion is between
     * the admin and the member.
     *
     * @param member the membership whose role moved
     * @param actor  whoever changed it
     */
    public void memberRoleChanged(GroupMember member, GroupMember actor) {
        raiseAbout(NotificationEvent.MEMBER_ROLE_CHANGED, member, actor);
    }

    /**
     * Tells the longest-standing survivor that the group is now theirs to run. There is no actor:
     * nobody chose this, it followed from the last admin leaving.
     *
     * @param heir the membership that inherited the seat
     */
    public void memberInheritedAdmin(GroupMember heir) {
        raiseAbout(NotificationEvent.MEMBER_INHERITED_ADMIN, heir, null);
    }

    private void raiseAbout(NotificationEvent event, GroupMember subject, GroupMember actor) {
        notificationHandoff.raiseGroupNotification(event,
                context(subject.getGroup(), actor)
                        .targetMemberUid(subject.getUid())
                        .targetName(nameOf(subject))
                        .build());
    }

    // Snapshotted rather than looked up, so a later rename cannot rewrite what somebody already
    // received. A null actor means there is no acting membership to name: a succession nobody
    // chose, or a platform admin acting on a group they are not a member of.
    private NotificationContext.NotificationContextBuilder context(Group group, GroupMember actor) {
        return NotificationContext.builder()
                .groupUid(group.getUid())
                .groupName(group.getName())
                .actorMemberUid(actor == null ? null : actor.getUid())
                .actorName(actor == null ? null : nameOf(actor));
    }

    private String nameOf(GroupMember member) {
        return member.getUser().getName();
    }
}
