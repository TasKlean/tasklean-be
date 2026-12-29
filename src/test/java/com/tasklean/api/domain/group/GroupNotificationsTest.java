package com.tasklean.api.domain.group;

import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.notification.catalog.ContextField;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.dispatch.NotificationHandoff;
import com.tasklean.api.domain.user.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * What a group or membership notification carries. Checked against the catalog rather than against
 * a literal, the dispatcher dropping an occurrence that left out a field its event declares.
 */
@ExtendWith(MockitoExtension.class)
class GroupNotificationsTest {

    @Mock
    private NotificationHandoff notificationHandoff;

    @InjectMocks
    private GroupNotifications groupNotifications;

    // ------------------------------------------------------------------ the declared contract

    @Test
    void everyGroupEvent_fillsWhatTheCatalogDeclares() {
        List<Runnable> raises = List.of(
                () -> groupNotifications.groupUpdated(group(), member(1L), List.of("name")),
                () -> groupNotifications.inviteCodeRotated(group(), member(1L)),
                () -> groupNotifications.groupDeleted(group(), member(1L)),
                () -> groupNotifications.memberJoined(member(2L)),
                () -> groupNotifications.memberAdded(member(2L), member(1L)),
                () -> groupNotifications.memberReadmitted(member(2L), member(1L)),
                () -> groupNotifications.memberLeft(member(2L)),
                () -> groupNotifications.memberRemoved(member(2L), member(1L)),
                () -> groupNotifications.memberRoleChanged(member(2L), member(1L)),
                () -> groupNotifications.memberInheritedAdmin(member(2L)));

        raises.forEach(Runnable::run);

        ArgumentCaptor<NotificationEvent> event = ArgumentCaptor.forClass(NotificationEvent.class);
        ArgumentCaptor<NotificationContext> context =
                ArgumentCaptor.forClass(NotificationContext.class);
        verify(notificationHandoff, times(raises.size()))
                .raiseGroupNotification(event.capture(), context.capture());

        for (int i = 0; i < raises.size(); i++) {
            Set<ContextField> declared = event.getAllValues().get(i).getContext();
            assertThat(context.getAllValues().get(i).filledFields())
                    .as("%s declares %s", event.getAllValues().get(i), declared)
                    .containsAll(declared);
        }
    }

    @Test
    void everyGroupEvent_raisedByAPlatformAdminFromOutside_stillFillsWhatItDeclares() {
        // The regression this exists for: adding a member is SUPER_ADMIN only and the group's own
        // endpoints admit one too, so there is often no acting membership to name. An event
        // declaring the actor would be dropped for exactly the caller most likely to act.
        groupNotifications.groupUpdated(group(), null, List.of("name"));
        groupNotifications.inviteCodeRotated(group(), null);
        groupNotifications.groupDeleted(group(), null);
        groupNotifications.memberAdded(member(2L), null);
        groupNotifications.memberReadmitted(member(2L), null);
        groupNotifications.memberRemoved(member(2L), null);
        groupNotifications.memberRoleChanged(member(2L), null);

        ArgumentCaptor<NotificationEvent> event = ArgumentCaptor.forClass(NotificationEvent.class);
        ArgumentCaptor<NotificationContext> context =
                ArgumentCaptor.forClass(NotificationContext.class);
        verify(notificationHandoff, times(7))
                .raiseGroupNotification(event.capture(), context.capture());

        for (int i = 0; i < 7; i++) {
            assertThat(context.getAllValues().get(i).filledFields())
                    .as("%s with no acting membership", event.getAllValues().get(i))
                    .containsAll(event.getAllValues().get(i).getContext());
            assertThat(context.getAllValues().get(i).actorMemberUid()).isNull();
        }
    }

    // ------------------------------------------------------------------ the snapshot

    @Test
    void memberAdded_always_snapshotsBothNames() {
        groupNotifications.memberAdded(member(2L), member(1L));

        NotificationContext context = captured();
        assertThat(context.groupName()).isEqualTo("Flat 3B");
        assertThat(context.targetMemberUid()).isEqualTo("gm-2");
        assertThat(context.targetName()).isEqualTo("Member 2");
        assertThat(context.actorName()).isEqualTo("Member 1");
    }

    @Test
    void memberJoined_always_namesTheJoinerAsBothActorAndSubject() {
        groupNotifications.memberJoined(member(2L));

        // Which is what leaves the group hearing it and the joiner not: the actor is dropped
        // downstream, so nobody is told they joined something they just joined.
        assertThat(captured().actorMemberUid()).isEqualTo("gm-2");
        assertThat(captured().targetMemberUid()).isEqualTo("gm-2");
    }

    @Test
    void memberInheritedAdmin_always_namesNoActor() {
        groupNotifications.memberInheritedAdmin(member(2L));

        // Nobody chose this: it followed from the last admin's account closing, so the heir has
        // to hear it rather than being dropped as the cause of it.
        assertThat(captured().actorMemberUid()).isNull();
        assertThat(captured().targetMemberUid()).isEqualTo("gm-2");
    }

    // ------------------------------------------------------------------ which edits are news

    @Test
    void groupUpdated_aFieldThatMatters_carriesOnlyThatOne() {
        groupNotifications.groupUpdated(group(), member(1L), List.of("name", "description"));

        assertThat(captured().changedFields()).containsExactly("name");
    }

    @Test
    void groupUpdated_aCorrectedTimeZone_isNews() {
        // It moves when a reminder reaches anyone living in a different zone, so it is not the
        // quiet kind of edit even though nothing on the group's own screen changes.
        groupNotifications.groupUpdated(group(), member(1L), List.of("timeZone"));

        assertThat(captured().changedFields()).containsExactly("timeZone");
    }

    @Test
    void groupUpdated_onlyTheDescription_raisesNothing() {
        groupNotifications.groupUpdated(group(), member(1L), List.of("description"));

        verifyNoInteractions(notificationHandoff);
    }

    @Test
    void groupUpdated_theInviteCode_raisesNothingBecauseThatHasItsOwnEvent() {
        groupNotifications.groupUpdated(group(), member(1L), List.of("inviteCode"));

        verifyNoInteractions(notificationHandoff);
    }

    // ------------------------------------------------------------------ fixtures

    private NotificationContext captured() {
        ArgumentCaptor<NotificationContext> context =
                ArgumentCaptor.forClass(NotificationContext.class);
        verify(notificationHandoff, atLeastOnce()).raiseGroupNotification(any(), context.capture());
        return context.getValue();
    }

    private Group group() {
        return Group.builder().idGroup(10L).uid("grp-1").name("Flat 3B").build();
    }

    private GroupMember member(Long id) {
        return GroupMember.builder()
                .idGroupMember(id)
                .uid("gm-" + id)
                .group(group())
                .user(User.builder().idUser(id).name("Member " + id).build())
                .build();
    }
}
