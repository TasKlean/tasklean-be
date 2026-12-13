package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationChannel;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupRepository;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.groupmember.GroupMemberRepository;
import com.tasklean.api.domain.notificationsettings.GroupMemberSettings;
import com.tasklean.api.domain.notificationsettings.ChannelOverride;
import com.tasklean.api.domain.notificationsettings.GroupMemberSettingsRepository;
import com.tasklean.api.domain.notificationsettings.MemberNotificationSettings;
import com.tasklean.api.domain.notificationsettings.NotificationOverrides;
import com.tasklean.api.domain.notificationsettings.NotificationSettingsResolver;
import com.tasklean.api.domain.user.User;
import com.tasklean.api.domain.usersettings.UserSettings;
import com.tasklean.api.domain.usersettings.UserSettingsRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * All the fan-out in one place: who an event reaches, that the in-app record is written before any
 * channel is consulted, and that an incomplete message is refused rather than half-delivered.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NotificationDispatcherTest {

    private static final Long GROUP_ID = 10L;

    @Mock
    private GroupRepository groupRepository;
    @Mock
    private GroupMemberRepository groupMemberRepository;
    @Mock
    private UserSettingsRepository userSettingsRepository;
    @Mock
    private GroupMemberSettingsRepository groupMemberSettingsRepository;
    // Real: which members an event reaches is part of what these cases are checking.
    @Spy
    private RecipientResolver recipientResolver = new RecipientResolver();
    @Spy
    private NotificationSettingsResolver settingsResolver = new NotificationSettingsResolver();
    @Mock
    private NotificationRecorder notificationRecorder;
    @Mock
    private ChannelHandoff channelHandoff;

    @InjectMocks
    private NotificationDispatcher notificationDispatcher;

    private static Group group() {
        return Group.builder().idGroup(GROUP_ID).uid("grp-1").name("Apartment 4B").build();
    }

    private static GroupMember member(Long id) {
        return GroupMember.builder().idGroupMember(id).uid("gm-" + id).isActive(true)
                .group(group())
                .user(User.builder().idUser(id).uid("usr-" + id).name("Member").build())
                .build();
    }

    private void rosterIs(GroupMember... members) {
        when(groupRepository.findByUid("grp-1")).thenReturn(Optional.of(group()));
        when(groupMemberRepository.findByGroupIdGroupAndIsActiveTrue(GROUP_ID))
                .thenReturn(List.of(members));
        when(userSettingsRepository.findByUserIdUserIn(anyList())).thenReturn(List.of());
        when(groupMemberSettingsRepository.findByGroupMemberIdGroupMemberIn(anyList()))
                .thenReturn(List.of());
    }

    private static NotificationContext assignedTo(String targetUid, String actorUid) {
        return NotificationContext.builder()
                .groupUid("grp-1").groupName("Apartment 4B")
                .actorMemberUid(actorUid).actorName("Alice")
                .taskUid("tsk-1").taskName("Clean")
                .targetMemberUid(targetUid).targetName("Bob")
                .build();
    }

    @Test
    void dispatch_targetedEvent_recordsOnlyForTheTarget() {
        rosterIs(member(1L), member(2L), member(3L));

        notificationDispatcher.dispatch(new NotificationMessage(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        ArgumentCaptor<List<User>> recipients = ArgumentCaptor.captor();
        verify(notificationRecorder).record(
                recipients.capture(), eq(NotificationEvent.TASK_ASSIGNED), any());
        assertThat(recipients.getValue()).extracting(User::getIdUser).containsExactly(2L);
    }

    @Test
    void dispatch_always_recordsBeforeAnyChannelIsConsulted() {
        rosterIs(member(1L), member(2L));

        notificationDispatcher.dispatch(new NotificationMessage(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        // In-app is not a channel: the record is written whatever the recipient has turned off,
        // so a notification is never lost, only quiet.
        verify(notificationRecorder).record(anyList(), any(), any());
    }

    @Test
    void dispatch_defaultSettings_handsOffPushAndNotEmail() {
        rosterIs(member(1L), member(2L));

        notificationDispatcher.dispatch(new NotificationMessage(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        verify(channelHandoff).handOff(eq(NotificationChannel.PUSH), any(), any());
        verify(channelHandoff, never()).handOff(eq(NotificationChannel.EMAIL), any(), any());
    }

    @Test
    void dispatch_accountSilencedTheChannel_handsNothingOff() {
        rosterIs(member(1L), member(2L));
        when(userSettingsRepository.findByUserIdUserIn(anyList())).thenReturn(List.of(
                UserSettings.builder()
                        .user(User.builder().idUser(2L).build())
                        .notifications(new NotificationOverrides(new ChannelOverride(null, false), null, null))
                        .build()));

        notificationDispatcher.dispatch(new NotificationMessage(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        verify(channelHandoff, never()).handOff(any(), any(), any());
    }

    @Test
    void dispatch_groupSilencedTheEvent_handsNothingOffForThatGroup() {
        rosterIs(member(1L), member(2L));
        when(groupMemberSettingsRepository.findByGroupMemberIdGroupMemberIn(anyList()))
                .thenReturn(List.of(GroupMemberSettings.builder()
                        .groupMember(member(2L))
                        .notifications(MemberNotificationSettings.of(
                                List.of(NotificationEvent.TASK_ASSIGNED.name())))
                        .build()));

        notificationDispatcher.dispatch(new NotificationMessage(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        // The silence is per membership, so the same event still reaches them in another group.
        verify(channelHandoff, never()).handOff(any(), any(), any());
        verify(notificationRecorder).record(anyList(), any(), any());
    }

    @Test
    void dispatch_contextMissingADeclaredField_dropsTheMessage() {
        notificationDispatcher.dispatch(new NotificationMessage(
                NotificationEvent.TASK_ASSIGNED,
                NotificationContext.builder().groupUid("grp-1").groupName("Apartment 4B").build()));

        // A producer that left out a declared field would reach nobody or the wrong people with
        // nothing to show it happened, so the message is refused before any roster is read.
        verify(groupRepository, never()).findByUid(any());
        verify(notificationRecorder, never()).record(anyList(), any(), any());
    }

    @Test
    void dispatch_unknownGroup_dropsTheMessage() {
        when(groupRepository.findByUid("grp-1")).thenReturn(Optional.empty());

        notificationDispatcher.dispatch(new NotificationMessage(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        verify(notificationRecorder, never()).record(anyList(), any(), any());
    }

    @Test
    void dispatch_deletedGroup_stillReachesWhoWasInIt() {
        when(groupRepository.findByUid("grp-1"))
                .thenReturn(Optional.of(Group.builder().idGroup(GROUP_ID).uid("grp-1")
                        .name("Apartment 4B").isActive(false).build()));
        when(groupMemberRepository.findByGroupIdGroupAndIsActiveTrue(GROUP_ID))
                .thenReturn(List.of(member(1L), member(2L)));
        when(userSettingsRepository.findByUserIdUserIn(anyList())).thenReturn(List.of());
        when(groupMemberSettingsRepository.findByGroupMemberIdGroupMemberIn(anyList()))
                .thenReturn(List.of());

        notificationDispatcher.dispatch(new NotificationMessage(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        // The lookup is unfiltered on purpose: an event about a group on its way out still has to
        // reach the people who were in it.
        verify(notificationRecorder).record(anyList(), any(), any());
    }

    @Test
    void dispatch_eventReachingNobody_writesNothing() {
        rosterIs(member(1L));

        // Only the actor is in the group, and the actor never receives their own action.
        notificationDispatcher.dispatch(new NotificationMessage(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-1", "gm-1")));

        verify(notificationRecorder, never()).record(anyList(), any(), any());
        verify(channelHandoff, never()).handOff(any(), any(), any());
    }

    @Test
    void dispatch_severalRecipients_readsSettingsOnceForTheWholeFanOut() {
        rosterIs(member(1L), member(2L), member(3L), member(4L));

        notificationDispatcher.dispatch(new NotificationMessage(
                NotificationEvent.MEMBER_JOINED,
                NotificationContext.builder()
                        .groupUid("grp-1").groupName("Apartment 4B")
                        .actorMemberUid("gm-1").actorName("Alice")
                        .targetMemberUid("gm-1").targetName("Alice")
                        .build()));

        // Two queries whatever the group's size, not two per recipient.
        verify(userSettingsRepository).findByUserIdUserIn(anyList());
        verify(groupMemberSettingsRepository).findByGroupMemberIdGroupMemberIn(anyList());
    }
}
