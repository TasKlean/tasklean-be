package com.tasklean.api.domain.notificationsettings;

import com.tasklean.api.common.exception.InvalidRequestException;
import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.groupmember.GroupMemberRepository;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notificationsettings.dto.GroupMemberSettingsRequest;
import com.tasklean.api.domain.notificationsettings.dto.GroupMemberSettingsResponse;
import com.tasklean.api.domain.user.User;
import com.tasklean.api.domain.usersettings.UserSettingsRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * A member's per-group preferences: a silence can only narrow, and only an active member has any.
 */
@ExtendWith(MockitoExtension.class)
class GroupMemberSettingsServiceTest {

    @Mock
    private GroupMemberRepository groupMemberRepository;

    @Mock
    private GroupMemberSettingsRepository settingsRepository;

    @Mock
    private UserSettingsRepository userSettingsRepository;

    @Mock
    private PlatformTransactionManager transactionManager;

    private GroupMemberSettingsService service;

    private static final String MEMBER_UID = "mem-1";
    private static final Long MEMBER_ID = 5L;
    private static final Long USER_ID = 1L;

    @BeforeEach
    void setUp() {
        service = new GroupMemberSettingsService(groupMemberRepository, settingsRepository,
                userSettingsRepository, new NotificationSettingsResolver(), transactionManager);
    }

    private void givenActiveMembership() {
        when(groupMemberRepository.findByUidAndIsActiveTrue(MEMBER_UID))
                .thenReturn(Optional.of(GroupMember.builder()
                        .idGroupMember(MEMBER_ID).uid(MEMBER_UID)
                        .user(User.builder().idUser(USER_ID).build())
                        .isActive(true).build()));
    }

    // The account has saved nothing, so every event sits at its catalog default.
    private void givenNoAccountOverrides() {
        when(userSettingsRepository.findByUserIdUser(USER_ID)).thenReturn(Optional.empty());
    }

    private void givenSilenced(String... eventNames) {
        when(settingsRepository.findByGroupMemberIdGroupMember(MEMBER_ID))
                .thenReturn(Optional.of(GroupMemberSettings.builder()
                        .notifications(MemberNotificationSettings.of(List.of(eventNames)))
                        .build()));
    }

    private GroupMemberSettingsRequest muting(NotificationEvent... events) {
        GroupMemberSettingsRequest request = new GroupMemberSettingsRequest();
        request.setMutedEvents(List.of(events));
        return request;
    }

    @Test
    void getSettings_membershipThatHasEnded_throwsNotFound() {
        when(groupMemberRepository.findByUidAndIsActiveTrue(MEMBER_UID))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getSettings(MEMBER_UID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getSettings_aSilence_narrowsAnEventTheAccountAllows() {
        givenActiveMembership();
        givenNoAccountOverrides();
        givenSilenced("TASK_ASSIGNED");

        GroupMemberSettingsResponse response = service.getSettings(MEMBER_UID);

        assertThat(response.mutedEvents()).containsExactly(NotificationEvent.TASK_ASSIGNED);
        assertThat(response.events())
                .filteredOn(entry -> entry.event() == NotificationEvent.TASK_ASSIGNED)
                .singleElement()
                .satisfies(entry -> assertThat(entry.push())
                        .as("push is on by default for this event, and the silence takes it away")
                        .isFalse());
    }

    @Test
    void getSettings_unknownStoredEventName_isIgnoredRatherThanFailing() {
        givenActiveMembership();
        givenNoAccountOverrides();
        givenSilenced("TASK_REMINDER");

        GroupMemberSettingsResponse response = service.getSettings(MEMBER_UID);

        assertThat(response.mutedEvents())
                .as("a silence naming an event the catalog has dropped is harmless, not fatal")
                .isEmpty();
        assertThat(response.events()).hasSize(24);
    }

    @Test
    void getSettings_noRowAtAll_silencesNothing() {
        givenActiveMembership();
        givenNoAccountOverrides();
        when(settingsRepository.findByGroupMemberIdGroupMember(MEMBER_ID))
                .thenReturn(Optional.empty());

        GroupMemberSettingsResponse response = service.getSettings(MEMBER_UID);

        assertThat(response.mutedEvents()).isEmpty();
        assertThat(response.events()).hasSize(24);
    }

    @Test
    void replaceSettings_replacesTheWholeSet() {
        givenActiveMembership();
        givenNoAccountOverrides();
        givenSilenced("MEMBER_JOINED");

        service.replaceSettings(MEMBER_UID, muting(NotificationEvent.ROUND_COMPLETED));

        assertThat(captureSaved().getNotifications().muted())
                .as("a PUT carries the whole state, so what it leaves out is unsilenced")
                .containsExactly("ROUND_COMPLETED");
    }

    @Test
    void replaceSettings_emptyList_storesNoDocument() {
        givenActiveMembership();
        givenNoAccountOverrides();
        givenSilenced("ROUND_COMPLETED");

        GroupMemberSettingsResponse response =
                service.replaceSettings(MEMBER_UID, new GroupMemberSettingsRequest());

        assertThat(captureSaved().getNotifications())
                .as("nothing silenced is stored as nothing, not as an empty list")
                .isNull();
        assertThat(response.mutedEvents()).isEmpty();
    }

    @Test
    void replaceSettings_sameEventTwice_storesItOnce() {
        givenActiveMembership();
        givenNoAccountOverrides();
        when(settingsRepository.findByGroupMemberIdGroupMember(MEMBER_ID))
                .thenReturn(Optional.empty());

        service.replaceSettings(MEMBER_UID,
                muting(NotificationEvent.ROUND_COMPLETED, NotificationEvent.ROUND_COMPLETED));

        assertThat(captureSaved().getNotifications().muted())
                .as("repeating an event means it once")
                .hasSize(1);
    }

    @Test
    void replaceSettings_accountNotice_throwsBeforeAnyWrite() {
        assertThatThrownBy(() -> service.replaceSettings(MEMBER_UID,
                muting(NotificationEvent.PASSWORD_CHANGED)))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("cannot be muted");

        verify(settingsRepository, never()).save(any());
    }

    private GroupMemberSettings captureSaved() {
        ArgumentCaptor<GroupMemberSettings> captor =
                ArgumentCaptor.forClass(GroupMemberSettings.class);
        verify(settingsRepository).save(captor.capture());
        return captor.getValue();
    }
}
