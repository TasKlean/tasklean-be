package com.tasklean.api.domain.group;

import com.tasklean.api.common.exception.BusinessRuleException;
import com.tasklean.api.common.exception.InvalidRequestException;
import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.domain.auditlog.AuditChanges;
import com.tasklean.api.domain.auditlog.AuditFieldChange;
import com.tasklean.api.domain.task.TaskTimeZoneShift;
import com.tasklean.api.domain.auditlog.AuditLogService;
import com.tasklean.api.domain.group.dto.GroupRequest;
import com.tasklean.api.domain.group.dto.GroupResponse;
import com.tasklean.api.domain.group.dto.MyGroupFilterRequest;
import com.tasklean.api.domain.group.dto.MyGroupResponse;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.groupmember.GroupMemberRepository;
import com.tasklean.api.domain.groupmember.GroupMemberRepository.GroupMemberCount;
import com.tasklean.api.domain.groupmember.GroupMemberService;
import com.tasklean.api.domain.groupmember.GroupRole;
import com.tasklean.api.domain.upload.UploadService;
import com.tasklean.api.domain.user.User;
import com.tasklean.api.domain.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GroupServiceTest {

    @Mock
    private GroupRepository groupRepository;

    @Mock
    private GroupMemberRepository groupMemberRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private AuditLogService auditLogService;

    @Mock
    private UploadService uploadService;

    @Mock
    private GroupMemberService groupMemberService;

    // Real rather than mocked: it depends on nothing, and two of these tests are about the
    // service handing it a list the counts have already landed on.
    @Spy
    private MyGroupFilter myGroupFilter = new MyGroupFilter();

    @Spy
    private Clock clock = Clock.systemUTC();

    @Mock
    private GroupNotifications groupNotifications;

    @Mock
    private TaskTimeZoneShift taskTimeZoneShift;

    @InjectMocks
    private GroupService groupService;

    @Test
    void createGroup_makesCreatorFirstGroupAdmin() {
        GroupRequest request = new GroupRequest();
        request.setName("Home");

        when(groupRepository.existsByInviteCode(any())).thenReturn(false);
        when(groupRepository.save(any(Group.class))).thenAnswer(i -> {
            Group g = i.getArgument(0);
            g.setIdGroup(10L);
            return g;
        });
        User creatorRef = User.builder().idUser(1L).build();
        when(userRepository.getReferenceById(1L)).thenReturn(creatorRef);
        when(groupMemberRepository.save(any(GroupMember.class))).thenAnswer(i -> i.getArgument(0));

        groupService.createGroup(request, 1L);

        ArgumentCaptor<GroupMember> captor = ArgumentCaptor.forClass(GroupMember.class);
        verify(groupMemberRepository).save(captor.capture());
        GroupMember created = captor.getValue();
        assertThat(created.getRole()).isEqualTo(GroupRole.GROUP_ADMIN);
        assertThat(created.getUser()).isEqualTo(creatorRef);
        assertThat(created.getIsActive()).isTrue();
        assertThat(created.getDateJoined()).isNotNull();
    }

    private Group group() {
        return Group.builder().idGroup(10L).uid("grp-1").name("Home")
                .timeZone("Europe/Ljubljana")
                .inviteCode("JOIN1234").isActive(true).build();
    }

    private GroupMemberCount count(Long groupId, Long total) {
        return new GroupMemberCount() {
            @Override
            public Long getGroupId() {
                return groupId;
            }

            @Override
            public Long getTotal() {
                return total;
            }
        };
    }

    private GroupRequest updateRequest() {
        GroupRequest r = new GroupRequest();
        r.setName("Renamed");
        r.setDescription("desc");
        // The group's own zone, which is what an edit form sends when it is not changing it.
        r.setTimeZone("Europe/Ljubljana");
        return r;
    }

    private AuditChanges capturedChanges() {
        ArgumentCaptor<AuditChanges> changes = ArgumentCaptor.forClass(AuditChanges.class);
        verify(auditLogService).recordEvent(any(), any(), any(), any(), any(), changes.capture());
        return changes.getValue();
    }

    private GroupMember membership(Group group, GroupRole role) {
        return GroupMember.builder()
                .idGroupMember(100L)
                .uid("gm-100")
                .group(group)
                .user(User.builder().idUser(1L).build())
                .role(role)
                .isActive(true)
                .dateJoined(LocalDateTime.now(ZoneOffset.UTC))
                .build();
    }

    @Test
    void getGroupByUid_found_returns() {
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.of(group()));
        assertThat(groupService.getGroupByUid("grp-1", 1L).getUid()).isEqualTo("grp-1");
    }

    @Test
    void getGroupByUid_missing_throws() {
        when(groupRepository.findByUidAndIsActiveTrue("nope")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> groupService.getGroupByUid("nope", 1L))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getGroupByUid_softDeletedGroup_doesNotFallBackToTheUnfilteredLookup() {
        // The 404 itself is covered above; what this pins is which query asks for it. A deleted
        // group stayed fully readable and editable by uid while the service used findByUid.
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> groupService.getGroupByUid("grp-1", 1L))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(groupRepository, never()).findByUid(anyString());
    }

    @Test
    void getGroupByUid_asGroupAdmin_includesInviteCode() {
        Group g = group();
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.of(g));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(1L, 10L))
                .thenReturn(Optional.of(membership(g, GroupRole.GROUP_ADMIN)));

        assertThat(groupService.getGroupByUid("grp-1", 1L).getInviteCode()).isEqualTo("JOIN1234");
    }

    @Test
    void getGroupByUid_asMember_carriesTheirOwnMembershipUid() {
        Group g = group();
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.of(g));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(1L, 10L))
                .thenReturn(Optional.of(membership(g, GroupRole.GROUP_MEMBER)));

        // Without it a client cannot answer "mine" - the board filters and the assignee field
        // both take a membership uid - and would have to read the whole roster to find itself.
        assertThat(groupService.getGroupByUid("grp-1", 1L).getMyMemberUid()).isEqualTo("gm-100");
    }

    @Test
    void getGroupByUid_asNonMember_carriesNoMembershipUid() {
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.of(group()));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(1L, 10L)).thenReturn(Optional.empty());

        assertThat(groupService.getGroupByUid("grp-1", 1L).getMyMemberUid()).isNull();
    }

    @Test
    void getGroupByUid_asPlainMember_hidesInviteCode() {
        Group g = group();
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.of(g));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(1L, 10L))
                .thenReturn(Optional.of(membership(g, GroupRole.GROUP_MEMBER)));

        assertThat(groupService.getGroupByUid("grp-1", 1L).getInviteCode()).isNull();
    }

    @Test
    void getMyGroups_returnsActiveGroupsWithCallerRole() {
        Group g = group();
        when(groupMemberRepository.findByUserIdUserAndIsActiveTrue(1L))
                .thenReturn(List.of(membership(g, GroupRole.GROUP_MEMBER)));

        List<MyGroupResponse> mine = groupService.getMyGroups(1L, new MyGroupFilterRequest());

        assertThat(mine).singleElement().satisfies(m -> {
            assertThat(m.getUid()).isEqualTo("grp-1");
            assertThat(m.getMyRole()).isEqualTo(GroupRole.GROUP_MEMBER);
        });
    }

    @Test
    void getMyGroups_skipsSoftDeletedGroups() {
        Group deleted = group();
        deleted.setIsActive(false);
        when(groupMemberRepository.findByUserIdUserAndIsActiveTrue(1L))
                .thenReturn(List.of(membership(deleted, GroupRole.GROUP_ADMIN)));

        assertThat(groupService.getMyGroups(1L, new MyGroupFilterRequest())).isEmpty();
    }

    @Test
    void getMyGroups_groupAdmin_includesInviteCodeToShare() {
        when(groupMemberRepository.findByUserIdUserAndIsActiveTrue(1L))
                .thenReturn(List.of(membership(group(), GroupRole.GROUP_ADMIN)));

        assertThat(groupService.getMyGroups(1L, new MyGroupFilterRequest()).getFirst().getInviteCode())
                .isEqualTo("JOIN1234");
    }

    @Test
    void getMyGroups_plainMember_hidesInviteCode() {
        when(groupMemberRepository.findByUserIdUserAndIsActiveTrue(1L))
                .thenReturn(List.of(membership(group(), GroupRole.GROUP_MEMBER)));

        assertThat(groupService.getMyGroups(1L, new MyGroupFilterRequest()).getFirst().getInviteCode()).isNull();
    }

    @Test
    void getMyGroups_narrowsByTheFilterItWasGiven() {
        when(groupMemberRepository.findByUserIdUserAndIsActiveTrue(1L))
                .thenReturn(List.of(membership(group(), GroupRole.GROUP_MEMBER)));

        MyGroupFilterRequest filter = new MyGroupFilterRequest();
        filter.setRole(List.of(GroupRole.GROUP_ADMIN));

        assertThat(groupService.getMyGroups(1L, filter)).isEmpty();
    }

    @Test
    void getMyGroups_membersDesc_ordersByCountsThatLandedFirst() {
        Group small = group();
        Group big = Group.builder().idGroup(11L).uid("grp-2").name("Away").isActive(true).build();
        when(groupMemberRepository.findByUserIdUserAndIsActiveTrue(1L)).thenReturn(List.of(
                membership(small, GroupRole.GROUP_MEMBER), membership(big, GroupRole.GROUP_MEMBER)));
        when(groupMemberRepository.countActiveByGroupIds(List.of(10L, 11L)))
                .thenReturn(List.of(count(10L, 2L), count(11L, 7L)));

        MyGroupFilterRequest filter = new MyGroupFilterRequest();
        filter.setSort(GroupSort.MEMBERS_DESC);

        assertThat(groupService.getMyGroups(1L, filter))
                .extracting(MyGroupResponse::getUid).containsExactly("grp-2", "grp-1");
    }

    @Test
    void getAllGroups_returnsList() {
        when(groupRepository.findAll()).thenReturn(List.of(group()));
        assertThat(groupService.getAllGroups()).hasSize(1);
    }

    // --- joinByInviteCode ---

    @Test
    void joinByInviteCode_newMember_joinsAsGroupMember() {
        Group g = group();
        when(groupRepository.findByInviteCode("JOIN1234")).thenReturn(Optional.of(g));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(1L, 10L)).thenReturn(Optional.empty());
        when(userRepository.getReferenceById(1L)).thenReturn(User.builder().idUser(1L).build());
        when(groupMemberRepository.save(any(GroupMember.class))).thenAnswer(i -> i.getArgument(0));

        MyGroupResponse joined = groupService.joinByInviteCode("JOIN1234", 1L);

        assertThat(joined.getUid()).isEqualTo("grp-1");
        assertThat(joined.getMyRole()).isEqualTo(GroupRole.GROUP_MEMBER);
        verify(auditLogService).recordEvent(any(), any(), any(), any(), any());
    }

    @Test
    void joinByInviteCode_newMember_tellsTheGroupSomebodyJoined() {
        Group g = group();
        when(groupRepository.findByInviteCode("JOIN1234")).thenReturn(Optional.of(g));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(1L, 10L)).thenReturn(Optional.empty());
        when(userRepository.getReferenceById(1L)).thenReturn(User.builder().idUser(1L).build());
        when(groupMemberRepository.save(any(GroupMember.class))).thenAnswer(i -> i.getArgument(0));

        groupService.joinByInviteCode("JOIN1234", 1L);

        verify(groupNotifications).memberJoined(any());
        verify(groupNotifications, never()).memberReadmitted(any(), any());
    }

    @Test
    void joinByInviteCode_formerMember_readsAsAReadmissionRatherThanAnArrival() {
        Group g = group();
        GroupMember left = GroupMember.builder().idGroupMember(5L).uid("gm-5").group(g)
                .user(User.builder().idUser(1L).build()).isActive(false).build();
        when(groupRepository.findByInviteCode("JOIN1234")).thenReturn(Optional.of(g));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(1L, 10L))
                .thenReturn(Optional.of(left));
        when(groupMemberRepository.save(any(GroupMember.class))).thenAnswer(i -> i.getArgument(0));

        groupService.joinByInviteCode("JOIN1234", 1L);

        // The same act as an admin adding them back, so it reads the same way to the group - and
        // the joiner is the actor either way, so they hear nothing themselves.
        verify(groupNotifications).memberReadmitted(eq(left), eq(left));
        verify(groupNotifications, never()).memberJoined(any());
    }

    @Test
    void joinByInviteCode_lowercaseCode_stillJoins() {
        Group g = group();
        when(groupRepository.findByInviteCode("JOIN1234")).thenReturn(Optional.of(g));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(1L, 10L)).thenReturn(Optional.empty());
        when(userRepository.getReferenceById(1L)).thenReturn(User.builder().idUser(1L).build());
        when(groupMemberRepository.save(any(GroupMember.class))).thenAnswer(i -> i.getArgument(0));

        assertThat(groupService.joinByInviteCode(" join1234 ", 1L).getUid()).isEqualTo("grp-1");
    }

    @Test
    void joinByInviteCode_unknownCode_throwsNotFound() {
        when(groupRepository.findByInviteCode("NOPE0000")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> groupService.joinByInviteCode("NOPE0000", 1L))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void joinByInviteCode_softDeletedGroup_throwsNotFound() {
        Group deleted = group();
        deleted.setIsActive(false);
        when(groupRepository.findByInviteCode("JOIN1234")).thenReturn(Optional.of(deleted));

        assertThatThrownBy(() -> groupService.joinByInviteCode("JOIN1234", 1L))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void joinByInviteCode_alreadyActiveMember_throwsBusinessRule() {
        Group g = group();
        when(groupRepository.findByInviteCode("JOIN1234")).thenReturn(Optional.of(g));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(1L, 10L))
                .thenReturn(Optional.of(membership(g, GroupRole.GROUP_MEMBER)));

        assertThatThrownBy(() -> groupService.joinByInviteCode("JOIN1234", 1L))
                .isInstanceOf(BusinessRuleException.class);
    }

    @Test
    void joinByInviteCode_previouslyLeft_reactivatesWithoutDuplicatingRow() {
        Group g = group();
        GroupMember left = membership(g, GroupRole.GROUP_ADMIN);
        left.setIsActive(false);
        left.setDateLeft(LocalDateTime.now(ZoneOffset.UTC));
        when(groupRepository.findByInviteCode("JOIN1234")).thenReturn(Optional.of(g));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(1L, 10L)).thenReturn(Optional.of(left));
        when(groupMemberRepository.save(any(GroupMember.class))).thenAnswer(i -> i.getArgument(0));

        MyGroupResponse joined = groupService.joinByInviteCode("JOIN1234", 1L);

        // The same row is reused (the unique (user_id, group_id) constraint allows only one),
        // and the admin role they held before leaving is not restored.
        ArgumentCaptor<GroupMember> captor = ArgumentCaptor.forClass(GroupMember.class);
        verify(groupMemberRepository).save(captor.capture());
        assertThat(captor.getValue()).isSameAs(left);
        assertThat(left.getIsActive()).isTrue();
        assertThat(left.getDateLeft()).isNull();
        assertThat(joined.getMyRole()).isEqualTo(GroupRole.GROUP_MEMBER);
    }

    @Test
    void updateGroup_success() {
        Group existing = group();
        when(groupRepository.findForUpdateByUid("grp-1")).thenReturn(Optional.of(existing));
        when(groupRepository.save(any(Group.class))).thenAnswer(i -> i.getArgument(0));

        groupService.updateGroup("grp-1", updateRequest(), 1L);

        assertThat(existing.getName()).isEqualTo("Renamed");
        // The photo is unchanged (the mocked attach answers null, as the fixture holds), so it
        // must not be named - that is the whole point of tracking per field.
        assertThat(capturedChanges().fields()).containsExactly("name", "description");
    }

    @Test
    void updateGroup_resendingTheSameValues_reportsNoChangedFields() {
        Group existing = group();
        GroupRequest unchanged = updateRequest();
        unchanged.setName(existing.getName());
        unchanged.setDescription(existing.getDescription());
        when(groupRepository.findForUpdateByUid("grp-1")).thenReturn(Optional.of(existing));
        when(groupRepository.save(any(Group.class))).thenAnswer(i -> i.getArgument(0));

        groupService.updateGroup("grp-1", unchanged, 1L);

        // Empty rather than absent - AuditLogServiceTest covers it writing no entry.
        assertThat(capturedChanges().fields()).isEmpty();
    }

    @Test
    void createGroup_always_storesTheGroupsTimeZone() {
        GroupRequest request = new GroupRequest();
        request.setName("Home");
        request.setTimeZone("America/New_York");

        when(groupRepository.existsByInviteCode(any())).thenReturn(false);
        when(groupRepository.save(any(Group.class))).thenAnswer(i -> {
            Group g = i.getArgument(0);
            g.setIdGroup(10L);
            return g;
        });
        when(userRepository.getReferenceById(1L)).thenReturn(User.builder().idUser(1L).build());
        when(groupMemberRepository.save(any(GroupMember.class))).thenAnswer(i -> i.getArgument(0));

        groupService.createGroup(request, 1L);

        ArgumentCaptor<Group> captor = ArgumentCaptor.forClass(Group.class);
        verify(groupRepository).save(captor.capture());
        assertThat(captor.getValue().getTimeZone()).isEqualTo("America/New_York");
    }

    @Test
    void updateGroup_aNewTimeZone_isTrackedWithBothValues() {
        Group existing = group();
        GroupRequest moved = updateRequest();
        moved.setTimeZone("America/New_York");
        when(groupRepository.findForUpdateByUid("grp-1")).thenReturn(Optional.of(existing));
        when(groupRepository.save(any(Group.class))).thenAnswer(i -> i.getArgument(0));

        groupService.updateGroup("grp-1", moved, 1L);

        assertThat(existing.getTimeZone()).isEqualTo("America/New_York");
        // Values shown, not names only: a zone is a presentational token, and knowing which clock a
        // group moved from is the whole use of the entry.
        assertThat(capturedChanges().entries())
                .anySatisfy(entry -> {
                    assertThat(entry.field()).isEqualTo("timeZone");
                    assertThat(entry.from()).isEqualTo("Europe/Ljubljana");
                    assertThat(entry.to()).isEqualTo("America/New_York");
                });
    }

    @Test
    void updateGroup_theSameTimeZoneResent_isNotReportedAsChanged() {
        // What an edit form does on every unrelated edit. Reported as a change it would tell the
        // whole group their clock moved each time somebody fixed a typo.
        Group existing = group();
        when(groupRepository.findForUpdateByUid("grp-1")).thenReturn(Optional.of(existing));
        when(groupRepository.save(any(Group.class))).thenAnswer(i -> i.getArgument(0));

        groupService.updateGroup("grp-1", updateRequest(), 1L);

        assertThat(capturedChanges().fields()).doesNotContain("timeZone");
    }

    @Test
    void updateGroup_keepTaskTimes_leavesEveryTaskWhereItIs() {
        Group existing = group();
        GroupRequest moved = updateRequest();
        moved.setTimeZone("America/New_York");
        moved.setKeepTaskTimes(true);
        when(groupRepository.findForUpdateByUid("grp-1")).thenReturn(Optional.of(existing));
        when(groupRepository.save(any(Group.class))).thenAnswer(i -> i.getArgument(0));

        groupService.updateGroup("grp-1", moved, 1L);

        // A due date is stored as the day and time somebody typed, so keeping the times of day
        // needs no work at all - they already read the same on the new zone.
        verify(taskTimeZoneShift, never()).keepMoments(any(), any());
        assertThat(capturedChanges().entries())
                .contains(AuditFieldChange.shown("keepTaskTimes", null, true));
    }

    @Test
    void updateGroup_keepTaskTimesAbsent_movesTheTasksFromTheZoneTheGroupHad() {
        Group existing = group();
        GroupRequest moved = updateRequest();
        moved.setTimeZone("America/New_York");
        when(groupRepository.findForUpdateByUid("grp-1")).thenReturn(Optional.of(existing));
        when(groupRepository.save(any(Group.class))).thenAnswer(i -> i.getArgument(0));

        groupService.updateGroup("grp-1", moved, 1L);

        // Absent means no, so the moments are kept and each task reads at a different hour. The
        // previous zone is read before the tracked sets replace it: handed the new one there would
        // be nothing to convert from.
        verify(taskTimeZoneShift).keepMoments(existing, "Europe/Ljubljana");
        assertThat(capturedChanges().entries())
                .contains(AuditFieldChange.shown("keepTaskTimes", null, false));
    }

    @Test
    void updateGroup_keepTaskTimesWithTheZoneUnchanged_movesNothing() {
        Group existing = group();
        GroupRequest same = updateRequest();
        same.setKeepTaskTimes(true);
        when(groupRepository.findForUpdateByUid("grp-1")).thenReturn(Optional.of(existing));
        when(groupRepository.save(any(Group.class))).thenAnswer(i -> i.getArgument(0));

        groupService.updateGroup("grp-1", same, 1L);

        // An edit form sends the flag with every save, so the zone having moved is the condition.
        verify(taskTimeZoneShift, never()).keepMoments(any(), any());
        assertThat(capturedChanges().fields()).doesNotContain("keepTaskTimes");
    }

    @Test
    void updateGroup_missing_throws() {
        when(groupRepository.findForUpdateByUid("nope")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> groupService.updateGroup("nope", updateRequest(), 1L))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void rotateInviteCode_replacesCodeAndAudits() {
        Group existing = group();
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.of(existing));
        when(groupRepository.existsByInviteCode(any())).thenReturn(false);
        when(groupRepository.save(any(Group.class))).thenAnswer(i -> i.getArgument(0));

        GroupResponse rotated = groupService.rotateInviteCode("grp-1", 1L);

        assertThat(rotated.getInviteCode())
                .isNotNull()
                .isNotEqualTo("JOIN1234");
        // Names the field, never the code - this is what tells a rotation from a rename, which
        // both record UPDATE on GROUP.
        assertThat(capturedChanges().fields()).containsExactly("inviteCode");
    }

    @Test
    void rotateInviteCode_missing_throws() {
        when(groupRepository.findByUidAndIsActiveTrue("nope")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> groupService.rotateInviteCode("nope", 1L))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void deleteGroup_success_softDeletes() {
        Group existing = group();
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.of(existing));

        groupService.deleteGroup("grp-1", 1L);

        assertThat(existing.getIsActive()).isFalse();
        verify(auditLogService).recordEvent(any(), any(), any(), any(), any());
    }

    @Test
    void deleteGroup_endsEveryMembershipAndReleasesThePhoto() {
        Group existing = group();
        existing.setPhotoUid("photo-1");
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.of(existing));

        groupService.deleteGroup("grp-1", 1L);

        // A membership outliving its group is what left a deleted group's photo uncollectable and
        // its members still authorized against it.
        verify(groupMemberService).deactivateAllForGroup(existing, 1L);
        verify(uploadService).releaseGroupPhoto(existing);
        assertThat(existing.getPhotoUid()).isNull();
    }

    @Test
    void deleteGroup_missing_throws() {
        when(groupRepository.findByUidAndIsActiveTrue("nope")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> groupService.deleteGroup("nope", 1L)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createGroup_withAPhoto_throwsInvalidRequest() {
        // An upload names the group it is for, so it cannot exist before the group does.
        GroupRequest request = new GroupRequest();
        request.setName("Home");
        request.setPhotoUid("some-upload");

        assertThatThrownBy(() -> groupService.createGroup(request, 1L))
                .isInstanceOf(InvalidRequestException.class);
        verify(groupRepository, never()).save(any());
    }

    @Test
    void updateGroup_photo_storesWhateverTheAttachAllows() {
        Group existing = group();
        when(groupRepository.findForUpdateByUid("grp-1")).thenReturn(Optional.of(existing));
        when(groupRepository.save(any(Group.class))).thenAnswer(i -> i.getArgument(0));
        GroupRequest request = updateRequest();
        request.setPhotoUid("new-upload");
        when(uploadService.attachGroupPhoto("new-upload", existing, 1L)).thenReturn("new-upload");

        groupService.updateGroup("grp-1", request, 1L);

        // The service never writes the uid the caller sent, only the one the attach vouched for.
        assertThat(existing.getPhotoUid()).isEqualTo("new-upload");
    }

    @Test
    void updateGroup_unusablePhoto_isNotSaved() {
        Group existing = group();
        when(groupRepository.findForUpdateByUid("grp-1")).thenReturn(Optional.of(existing));
        GroupRequest request = updateRequest();
        request.setPhotoUid("never-uploaded");
        when(uploadService.attachGroupPhoto("never-uploaded", existing, 1L))
                .thenThrow(new InvalidRequestException("nope"));

        assertThatThrownBy(() -> groupService.updateGroup("grp-1", request, 1L))
                .isInstanceOf(InvalidRequestException.class);
        verify(groupRepository, never()).save(any());
    }
}
