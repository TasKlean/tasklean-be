package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationChannel;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupClock;
import com.tasklean.api.domain.group.GroupRepository;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.notificationsettings.QuietHours;
import com.tasklean.api.domain.groupmember.GroupMemberRepository;
import com.tasklean.api.domain.notificationsettings.GroupMemberSettings;
import com.tasklean.api.domain.notificationsettings.ChannelOverride;
import com.tasklean.api.domain.device.Device;
import com.tasklean.api.domain.notification.NotificationSettingsLink;
import com.tasklean.api.domain.notificationsettings.GroupMemberSettingsRepository;
import com.tasklean.api.domain.pushsubscription.PushSubscription;
import com.tasklean.api.domain.pushsubscription.PushSubscriptionRepository;
import com.tasklean.api.domain.notificationsettings.MemberNotificationSettings;
import com.tasklean.api.domain.notificationsettings.NotificationOverrides;
import com.tasklean.api.domain.notificationsettings.NotificationSettingsResolver;
import com.tasklean.api.domain.notification.dispatch.message.AccountEmailMessage;
import com.tasklean.api.domain.notification.dispatch.message.AccountNotificationMessage;
import com.tasklean.api.domain.notification.dispatch.message.ChannelMessage;
import com.tasklean.api.domain.notification.dispatch.message.NotificationMessage;
import com.tasklean.api.domain.notification.dispatch.message.NotificationRecipient;
import com.tasklean.api.domain.notification.dispatch.message.PushMessage;
import com.tasklean.api.domain.notification.dispatch.message.PushRecipient;
import com.tasklean.api.domain.user.User;
import com.tasklean.api.domain.user.UserRepository;
import com.tasklean.api.domain.usersettings.AppLocale;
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

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Set;
import java.time.Clock;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.doReturn;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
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
    private UserRepository userRepository;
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
    @Mock
    private PushSubscriptionRepository pushSubscriptionRepository;
    @Spy
    private Clock clock = Clock.systemUTC();
    // Real: the link a notification carries is the one tap out that push being on by default rests
    // on, so what is actually handed off is worth asserting rather than stubbing.
    @Spy
    private NotificationSettingsLink settingsLink =
            new NotificationSettingsLink("https://app.tasklean.com");

    // Real, both: each is a pure function over a zone and the clock, so a stub would prove nothing
    // about whether the right person is kept quiet.
    @Spy
    private QuietHours quietHours = new QuietHours(Clock.systemUTC());
    @Spy
    private GroupClock groupClock = new GroupClock(Clock.systemUTC());
    @Spy
    private ReaderClock readerClock = new ReaderClock();

    @InjectMocks
    private NotificationDispatcher notificationDispatcher;

    private static Group group() {
        return Group.builder().idGroup(GROUP_ID).uid("grp-1").name("Apartment 4B")
                .timeZone("UTC").build();
    }

    private static GroupMember member(Long id) {
        return GroupMember.builder().idGroupMember(id).uid("gm-" + id).isActive(true)
                .group(group())
                .user(User.builder().idUser(id).uid("usr-" + id).name("Member")
                        .email("member" + id + "@tasklean.app").build())
                .build();
    }

    @Test
    void dispatch_quietHoursOpen_handsNothingOffButStillRecords() {
        GroupMember target = member(2L);
        rosterIs(member(1L), target);
        subscribedDevice(target, "sub-1");
        doReturn(true).when(quietHours).areOpen(any(), any());

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        // Quiet hours keep a notification quiet, they never lose it: the in-app record is written
        // before any channel is consulted, so it is waiting whenever the recipient looks.
        verify(notificationRecorder).recordGroupEvent(anyList(), any(), any());
        verify(channelHandoff, never()).handOff(any(PushMessage.class));
        verify(channelHandoff, never()).handOff(any(NotificationChannel.class), any());
    }

    @Test
    void dispatch_recipientWithTheirOwnZone_isJudgedOnIt() {
        GroupMember target = member(2L);
        rosterIs(member(1L), target);
        accountZoneIs(target, "America/New_York");

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        // "Quiet from 22:00" is 22:00 where the person is, not where the group is.
        verify(quietHours).areOpen(any(), eq(ZoneId.of("America/New_York")));
    }

    @Test
    void dispatch_recipientWithNoZoneRecorded_isJudgedOnTheGroups() {
        GroupMember target = member(2L);
        rosterIs(member(1L), target);

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        // Most accounts have no settings row at all, so the group they are hearing about is the
        // best guess available - and a group event always has one, so this is never UTC by default.
        verify(quietHours, atLeastOnce()).areOpen(isNull(), eq(ZoneId.of("UTC")));
    }

    /** Gives one member an account settings row carrying a zone of their own. */
    private void accountZoneIs(GroupMember owner, String zone) {
        UserSettings settings = new UserSettings();
        settings.setUser(owner.getUser());
        settings.setTimeZone(zone);
        when(userSettingsRepository.findByUserIdUserIn(anyList())).thenReturn(List.of(settings));
    }

    private void rosterIs(GroupMember... members) {
        when(groupRepository.findByUid("grp-1")).thenReturn(Optional.of(group()));
        when(groupMemberRepository.findByGroupIdGroupAndIsActiveTrue(GROUP_ID))
                .thenReturn(List.of(members));
        when(userSettingsRepository.findByUserIdUserIn(anyList())).thenReturn(List.of());
        when(groupMemberSettingsRepository.findByGroupMemberIdGroupMemberIn(anyList()))
                .thenReturn(List.of());
        when(pushSubscriptionRepository.findDeliverableForUsers(anyList(), any()))
                .thenReturn(List.of());
    }

    /** Gives a member one signed-in, subscribed device - what the fan-out actually sends to. */
    private void subscribedDevice(GroupMember owner, String subscriptionUid) {
        Device device = Device.builder().idDevice(owner.getIdGroupMember())
                .uid("dev-" + subscriptionUid).user(owner.getUser()).isActive(true).build();
        when(pushSubscriptionRepository.findDeliverableForUsers(anyList(), any()))
                .thenReturn(List.of(PushSubscription.builder().uid(subscriptionUid).device(device)
                        .endpoint("https://push.example.com/" + subscriptionUid)
                        .p256dh("p256dh").auth("auth").build()));
    }

    private static PushSubscription address(String uid, Device device) {
        return PushSubscription.builder().uid(uid).device(device)
                .endpoint("https://push.example.com/" + uid).p256dh("p256dh").auth("auth").build();
    }

    @Test
    void dispatch_somebodyRemoved_reachesThemEvenThoughTheyAreOffTheRoster() {
        GroupMember departed = member(9L);
        departed.setIsActive(false);
        rosterIs(member(1L));
        when(groupMemberRepository.findWithUserByUid("gm-9")).thenReturn(Optional.of(departed));

        notificationDispatcher.dispatch(NotificationMessage.of(NotificationEvent.MEMBER_REMOVED,
                NotificationContext.builder().groupUid("grp-1").groupName("Apartment 4B")
                        .targetMemberUid("gm-9").targetName("Bob").build()));

        // Every rule is drawn from the active roster, which they left the moment it happened - so
        // without the exception the one person who cannot learn this any other way is the only one
        // not told.
        ArgumentCaptor<List<GroupMember>> told = ArgumentCaptor.captor();
        verify(notificationRecorder).recordGroupEvent(told.capture(), any(), any());
        assertThat(told.getValue()).extracting(m -> m.getUser().getUid()).contains("usr-9");
    }

    @Test
    void dispatch_anEventAboutSomebodyStillInTheGroup_doesNotGoLookingOffTheRoster() {
        GroupMember target = member(2L);
        rosterIs(member(1L), target);

        notificationDispatcher.dispatch(NotificationMessage.of(NotificationEvent.MEMBER_REMOVED,
                NotificationContext.builder().groupUid("grp-1").groupName("Apartment 4B")
                        .targetMemberUid("gm-2").targetName("Bob").build()));

        // The roster already has them, so the extra query is not made at all.
        verify(groupMemberRepository, never()).findWithUserByUid(any());
    }

    @Test
    void dispatch_aDepartedSubjectFromAnotherGroup_isNotTold() {
        GroupMember outsider = GroupMember.builder().idGroupMember(99L).uid("gm-99")
                .isActive(false)
                .group(Group.builder().idGroup(77L).uid("grp-other").name("Flat 9").timeZone("UTC").build())
                .user(User.builder().idUser(99L).uid("usr-99").name("Outsider")
                        .email("outsider@tasklean.app").build())
                .build();
        rosterIs(member(1L));
        when(groupMemberRepository.findWithUserByUid("gm-99")).thenReturn(Optional.of(outsider));

        notificationDispatcher.dispatch(NotificationMessage.of(NotificationEvent.MEMBER_REMOVED,
                NotificationContext.builder().groupUid("grp-1").groupName("Apartment 4B")
                        .targetMemberUid("gm-99").targetName("Outsider").build()));

        // The lookup is unfiltered by group, so without the check a uid from another household
        // would be notified about this one.
        ArgumentCaptor<List<GroupMember>> told = ArgumentCaptor.captor();
        verify(notificationRecorder).recordGroupEvent(told.capture(), any(), any());
        assertThat(told.getValue()).extracting(m -> m.getUser().getUid()).doesNotContain("usr-99");
    }

    // A written-off round, the one event the catalog lets declare a due date.
    private static NotificationContext missedRound(String stakeUid) {
        return NotificationContext.builder()
                .groupUid("grp-1").groupName("Apartment 4B")
                .taskUid("tsk-1").taskName("Clean")
                .stakeMemberUids(Set.of(stakeUid))
                .dueDate(LocalDate.parse("2026-12-30"))
                .dueTime(LocalTime.of(19, 0))
                .dueZone("Europe/Ljubljana")
                .build();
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

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        ArgumentCaptor<List<GroupMember>> recipients = ArgumentCaptor.captor();
        verify(notificationRecorder).recordGroupEvent(
                recipients.capture(), eq(NotificationEvent.TASK_ASSIGNED), any());
        assertThat(recipients.getValue())
                .extracting(m -> m.getUser().getIdUser()).containsExactly(2L);
    }

    @Test
    void dispatch_always_recordsBeforeAnyChannelIsConsulted() {
        rosterIs(member(1L), member(2L));

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        // In-app is not a channel: the record is written whatever the recipient has turned off,
        // so a notification is never lost, only quiet.
        verify(notificationRecorder).recordGroupEvent(anyList(), any(), any());
    }

    @Test
    void dispatch_defaultSettings_handsOffPushAndNotEmail() {
        GroupMember target = member(2L);
        rosterIs(member(1L), target);
        subscribedDevice(target, "sub-1");

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        verify(channelHandoff).handOff(any(PushMessage.class));
        verify(channelHandoff, never()).handOff(eq(NotificationChannel.EMAIL), any());
    }

    @Test
    void dispatch_aPush_carriesTheGroupScopedSettingsLink() {
        GroupMember target = member(2L);
        rosterIs(member(1L), target);
        subscribedDevice(target, "sub-1");

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        // Push is on by default for every group event, which rests on the way out being one tap
        // from the notification rather than a settings screen somebody has to go looking for.
        ArgumentCaptor<PushMessage> handed = ArgumentCaptor.captor();
        verify(channelHandoff).handOff(handed.capture());
        assertThat(handed.getValue().settingsUrl())
                .isEqualTo("https://app.tasklean.com/app/groups/grp-1/settings/notifications");
    }

    @Test
    void dispatch_noSubscribedDevice_handsOffNoPushAtAll() {
        rosterIs(member(1L), member(2L));

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        // Push being on by default is a willingness to receive one, not an address to send to:
        // without a subscription there is nowhere for it to go.
        verify(channelHandoff, never()).handOff(any(PushMessage.class));
    }

    @Test
    void dispatch_severalSignedInDevices_handsOffOnePushEach() {
        GroupMember target = member(2L);
        rosterIs(member(1L), target);
        Device phone = Device.builder().idDevice(21L).uid("dev-phone").user(target.getUser())
                .isActive(true).build();
        Device laptop = Device.builder().idDevice(22L).uid("dev-laptop").user(target.getUser())
                .isActive(true).build();
        when(pushSubscriptionRepository.findDeliverableForUsers(anyList(), any())).thenReturn(
                List.of(address("sub-phone", phone), address("sub-laptop", laptop)));

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        ArgumentCaptor<PushMessage> sent = ArgumentCaptor.forClass(PushMessage.class);
        verify(channelHandoff, times(2)).handOff(sent.capture());
        assertThat(sent.getAllValues()).extracting(m -> m.subscription().uid())
                .containsExactlyInAnyOrder("sub-phone", "sub-laptop");
    }

    @Test
    void dispatch_anyNotification_readsPushAddressesOnceForTheWholeRoster() {
        rosterIs(member(1L), member(2L), member(3L));

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.MEMBER_JOINED, NotificationContext.builder()
                        .groupUid("grp-1").groupName("Apartment 4B")
                        .actorMemberUid("gm-1").actorName("Alice")
                        .targetMemberUid("gm-1").targetName("Alice")
                        .build()));

        // One query for the roster, not one per recipient: this runs on every notification raised.
        verify(pushSubscriptionRepository).findDeliverableForUsers(anyList(), any());
    }

    @Test
    void dispatch_accountSilencedTheChannel_handsNothingOff() {
        rosterIs(member(1L), member(2L));
        when(userSettingsRepository.findByUserIdUserIn(anyList())).thenReturn(List.of(
                UserSettings.builder()
                        .user(User.builder().idUser(2L).build())
                        .notifications(new NotificationOverrides(new ChannelOverride(null, false), null, null))
                        .build()));

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        verify(channelHandoff, never()).handOff(any(), any());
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

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        // The silence is per membership, so the same event still reaches them in another group.
        verify(channelHandoff, never()).handOff(any(), any());
        verify(notificationRecorder).recordGroupEvent(anyList(), any(), any());
    }

    @Test
    void dispatch_contextMissingADeclaredField_dropsTheMessage() {
        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED,
                NotificationContext.builder().groupUid("grp-1").groupName("Apartment 4B").build()));

        // A producer that left out a declared field would reach nobody or the wrong people with
        // nothing to show it happened, so the message is refused before any roster is read.
        verify(groupRepository, never()).findByUid(any());
        verify(notificationRecorder, never()).recordGroupEvent(anyList(), any(), any());
    }

    @Test
    void dispatch_unknownGroup_dropsTheMessage() {
        when(groupRepository.findByUid("grp-1")).thenReturn(Optional.empty());

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        verify(notificationRecorder, never()).recordGroupEvent(anyList(), any(), any());
    }

    @Test
    void dispatch_deletedGroup_stillReachesWhoWasInIt() {
        when(groupRepository.findByUid("grp-1"))
                .thenReturn(Optional.of(Group.builder().idGroup(GROUP_ID).uid("grp-1")
                        .name("Apartment 4B").timeZone("UTC").isActive(false).build()));
        when(groupMemberRepository.findByGroupIdGroupAndIsActiveTrue(GROUP_ID))
                .thenReturn(List.of(member(1L), member(2L)));
        when(userSettingsRepository.findByUserIdUserIn(anyList())).thenReturn(List.of());
        when(groupMemberSettingsRepository.findByGroupMemberIdGroupMemberIn(anyList()))
                .thenReturn(List.of());

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        // The lookup is unfiltered on purpose: an event about a group on its way out still has to
        // reach the people who were in it.
        verify(notificationRecorder).recordGroupEvent(anyList(), any(), any());
    }

    @Test
    void dispatch_eventReachingNobody_writesNothing() {
        rosterIs(member(1L));

        // Only the actor is in the group, and the actor never receives their own action.
        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-1", "gm-1")));

        verify(notificationRecorder, never()).recordGroupEvent(anyList(), any(), any());
        verify(channelHandoff, never()).handOff(any(), any());
    }

    @Test
    void dispatch_severalRecipients_readsSettingsOnceForTheWholeFanOut() {
        rosterIs(member(1L), member(2L), member(3L), member(4L));

        notificationDispatcher.dispatch(NotificationMessage.of(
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

    // --- the resolved recipient: what a sender gets, and all it gets ---

    @Test
    void dispatch_emailTurnedOn_resolvesTheRecipientsAddressAndLanguage() {
        rosterIs(member(1L), member(2L));
        when(userSettingsRepository.findByUserIdUserIn(anyList())).thenReturn(List.of(
                UserSettings.builder()
                        .user(User.builder().idUser(2L).build())
                        .locale(AppLocale.SL)
                        // Email is off by default, and the address is the thing being asserted.
                        .notifications(new NotificationOverrides(
                                new ChannelOverride(true, null), null, null))
                        .build()));

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        // An entity cannot cross a queue, so the hand-off carries the address and the language
        // resolved - a sender that had to look either up could not live outside this process.
        ArgumentCaptor<ChannelMessage> handed = ArgumentCaptor.captor();
        verify(channelHandoff).handOff(eq(NotificationChannel.EMAIL), handed.capture());
        assertThat(handed.getValue().recipient())
                .isEqualTo(new NotificationRecipient("usr-2", "gm-2",
                        "member2@tasklean.app", AppLocale.SL, "UTC"));
    }

    @Test
    void dispatch_aPush_carriesNoAddressBecauseItNeedsNone() {
        GroupMember target = member(2L);
        rosterIs(member(1L), target);
        subscribedDevice(target, "sub-1");

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        ArgumentCaptor<PushMessage> handed = ArgumentCaptor.captor();
        verify(channelHandoff).handOff(handed.capture());
        assertThat(handed.getValue().recipient())
                .isEqualTo(new PushRecipient("usr-2", "gm-2", UserSettings.DEFAULT_LOCALE, "UTC"));
    }

    @Test
    void dispatch_recipientWithNoSettingsRow_fallsBackToTheDefaultLanguage() {
        GroupMember target = member(2L);
        rosterIs(member(1L), target);
        subscribedDevice(target, "sub-1");

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, assignedTo("gm-2", "gm-1")));

        ArgumentCaptor<PushMessage> handed = ArgumentCaptor.captor();
        verify(channelHandoff).handOff(handed.capture());
        assertThat(handed.getValue().recipient().locale()).isEqualTo(UserSettings.DEFAULT_LOCALE);
    }

    @Test
    void dispatch_aDatedEvent_sendsTheReadersClockAndRecordsUtc() {
        GroupMember target = member(2L);
        rosterIs(member(1L), target);
        subscribedDevice(target, "sub-1");
        accountZoneIs(target, "America/New_York");

        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.ROUND_MISSED, missedRound("gm-2")));

        // The contrast is the point. A sender has no database and one line to print a time in, so
        // it is handed the reading; a browser converts for itself and would convert twice.
        ArgumentCaptor<PushMessage> handed = ArgumentCaptor.captor();
        verify(channelHandoff).handOff(handed.capture());
        assertThat(handed.getValue().context().dueTime()).isEqualTo(LocalTime.of(13, 0));
        assertThat(handed.getValue().context().dueZone()).isEqualTo("America/New_York");
        assertThat(handed.getValue().recipient().timeZone()).isEqualTo("America/New_York");

        ArgumentCaptor<NotificationContext> recorded = ArgumentCaptor.captor();
        verify(notificationRecorder).recordGroupEvent(anyList(), any(), recorded.capture());
        assertThat(recorded.getValue().dueTime()).isEqualTo(LocalTime.of(19, 0));
        assertThat(recorded.getValue().dueZone()).isEqualTo("Europe/Ljubljana");
    }

    // --- account notices: one recipient, no settings, email only ---

    @Test
    void dispatch_accountNotice_recordsForTheSubjectAndHandsOffTheEmail() {
        User subject = User.builder().idUser(7L).uid("usr-7").email("sub@tasklean.app").build();
        when(userRepository.findByUid("usr-7")).thenReturn(Optional.of(subject));
        when(userSettingsRepository.findByUserIdUser(7L)).thenReturn(Optional.empty());

        notificationDispatcher.dispatch(AccountNotificationMessage.of(
                NotificationEvent.PASSWORD_CHANGED, "usr-7",
                NotificationContext.builder().build(), null));

        // Recorded like anything else, by N20: somebody who deleted the email still finds it here.
        verify(notificationRecorder).recordAccountNotice(
                eq(subject), eq(NotificationEvent.PASSWORD_CHANGED), any());
        ArgumentCaptor<AccountEmailMessage> handed = ArgumentCaptor.captor();
        verify(channelHandoff).handOff(handed.capture());
        assertThat(handed.getValue().recipient())
                .isEqualTo(new NotificationRecipient("usr-7", null,
                        "sub@tasklean.app", UserSettings.DEFAULT_LOCALE, null));
    }

    @Test
    void dispatch_accountNoticeWithAZoneRecorded_carriesIt() {
        User subject = User.builder().idUser(7L).uid("usr-7").email("sub@tasklean.app").build();
        when(userRepository.findByUid("usr-7")).thenReturn(Optional.of(subject));
        UserSettings settings = new UserSettings();
        settings.setLocale(AppLocale.SL);
        settings.setTimeZone("Europe/Ljubljana");
        when(userSettingsRepository.findByUserIdUser(7L)).thenReturn(Optional.of(settings));

        notificationDispatcher.dispatch(AccountNotificationMessage.of(
                NotificationEvent.PASSWORD_CHANGED, "usr-7",
                NotificationContext.builder().build(), null));

        // One read for both: no group here to fall back on, so the zone is the subject's own or
        // none at all - and the language comes off the same row rather than a second query.
        ArgumentCaptor<AccountEmailMessage> handed = ArgumentCaptor.captor();
        verify(channelHandoff).handOff(handed.capture());
        assertThat(handed.getValue().recipient())
                .isEqualTo(new NotificationRecipient("usr-7", null, "sub@tasklean.app",
                        AppLocale.SL, "Europe/Ljubljana"));
        verify(userSettingsRepository).findByUserIdUser(7L);
    }

    @Test
    void dispatch_accountNotice_consultsNoSettings() {
        User subject = User.builder().idUser(7L).uid("usr-7").email("sub@tasklean.app").build();
        when(userRepository.findByUid("usr-7")).thenReturn(Optional.of(subject));

        notificationDispatcher.dispatch(AccountNotificationMessage.of(
                NotificationEvent.TWO_FACTOR_ENABLED, "usr-7",
                NotificationContext.builder().build(), null));

        // Not configurable, by N20, so nothing a user can set may suppress one.
        verify(channelHandoff).handOff(any(AccountEmailMessage.class));
        verify(groupMemberSettingsRepository, never()).findByGroupMemberIdGroupMemberIn(anyList());
    }

    @Test
    void dispatch_accountNoticeForAnUnknownUser_failsSoTheMessageIsRetried() {
        when(userRepository.findByUid("usr-gone")).thenReturn(Optional.empty());

        // Thrown rather than dropped: an essential notice is published from inside the producer's
        // transaction, so the usual reason the subject is missing is that the commit has not landed
        // yet. Acking here lost a verification code in silence while the request answered 200.
        assertThatThrownBy(() -> notificationDispatcher.dispatch(AccountNotificationMessage.of(
                NotificationEvent.PASSWORD_CHANGED, "usr-gone",
                NotificationContext.builder().build(), null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PASSWORD_CHANGED");

        verify(notificationRecorder, never()).recordAccountNotice(any(), any(), any());
        verify(channelHandoff, never()).handOff(any(AccountEmailMessage.class));
    }

    // --- the two shapes are not interchangeable ---

    @Test
    void dispatch_accountEventRaisedAsAGroupEvent_dropsTheMessage() {
        notificationDispatcher.dispatch(NotificationMessage.of(
                NotificationEvent.PASSWORD_CHANGED, NotificationContext.builder().build()));

        // It would look for a group that an account notice never has.
        verify(groupRepository, never()).findByUid(any());
        verify(notificationRecorder, never()).recordGroupEvent(anyList(), any(), any());
    }

    @Test
    void dispatch_groupEventRaisedAsAnAccountNotice_dropsTheMessage() {
        notificationDispatcher.dispatch(AccountNotificationMessage.of(
                NotificationEvent.TASK_ASSIGNED, "usr-1",
                assignedTo("gm-2", "gm-1"), null));

        // It would reach one person instead of everybody with a stake in the task.
        verify(userRepository, never()).findByUid(any());
        verify(notificationRecorder, never()).recordAccountNotice(any(), any(), any());
    }
}
