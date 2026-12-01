package com.tasklean.api.domain.tag;

import com.tasklean.api.common.RecordStatus;
import com.tasklean.api.common.exception.DuplicateResourceException;
import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.domain.auditlog.AuditAction;
import com.tasklean.api.domain.auditlog.AuditEntityType;
import com.tasklean.api.domain.auditlog.AuditLogService;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupRepository;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.groupmember.GroupMemberRepository;
import com.tasklean.api.domain.groupmember.GroupRole;
import com.tasklean.api.domain.tag.dto.TagCreateRequest;
import com.tasklean.api.domain.tag.dto.TagUpdateRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TagServiceTest {

    @Mock
    private TagRepository tagRepository;
    @Mock
    private GroupRepository groupRepository;
    @Mock
    private GroupMemberRepository groupMemberRepository;
    @Mock
    private AuditLogService auditLogService;
    @InjectMocks
    private TagService tagService;

    private static final Long GROUP_ID = 10L;
    private static final Long CALLER_USER_ID = 99L;
    private static final String UID = "tag-1";

    private Group group() {
        return Group.builder().idGroup(GROUP_ID).uid("grp-1").isActive(true).build();
    }

    private Tag tag(Long id, String name) {
        return Tag.builder().idTag(id).uid("tag-" + id).name(name)
                .isActive(true).group(group()).build();
    }

    private TagCreateRequest createRequest(String name) {
        TagCreateRequest r = new TagCreateRequest();
        r.setGroupUid("grp-1");
        r.setName(name);
        r.setColor("#2ECC71");
        return r;
    }

    private TagUpdateRequest updateRequest(String name) {
        TagUpdateRequest r = new TagUpdateRequest();
        r.setName(name);
        return r;
    }

    private void callerIs(GroupRole role) {
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(CALLER_USER_ID, GROUP_ID))
                .thenReturn(Optional.of(GroupMember.builder()
                        .idGroupMember(4L).role(role).isActive(true).group(group()).build()));
    }

    private void groupExists() {
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.of(group()));
    }

    private void savesWhatItIsGiven() {
        when(tagRepository.save(any(Tag.class))).thenAnswer(i -> i.getArgument(0));
    }

    private Tag saved() {
        ArgumentCaptor<Tag> saved = ArgumentCaptor.forClass(Tag.class);
        verify(tagRepository).save(saved.capture());
        return saved.getValue();
    }

    @Test
    void getTagByUid_found_returnsIt() {
        when(tagRepository.findByUidAndIsActiveTrue(UID)).thenReturn(Optional.of(tag(1L, "quick")));

        assertThat(tagService.getTagByUid(UID).getName()).isEqualTo("quick");
    }

    @Test
    void getTagByUid_deleted_isNotFound() {
        when(tagRepository.findByUidAndIsActiveTrue(UID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> tagService.getTagByUid(UID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void searchTags_noSearch_asksForTheWholeList() {
        groupExists();
        when(tagRepository.searchActive(GROUP_ID, "")).thenReturn(List.of(tag(1L, "quick")));

        // An absent search becomes an empty string, which the LIKE treats as "everything" - so
        // there is one query for both cases rather than a branch.
        assertThat(tagService.searchTags("grp-1", null, RecordStatus.ACTIVE)).hasSize(1);
    }

    @Test
    void searchTags_searchTrimmed_beforeItIsMatched() {
        groupExists();
        when(tagRepository.searchActive(GROUP_ID, "quick")).thenReturn(List.of(tag(1L, "quick")));

        assertThat(tagService.searchTags("grp-1", "  quick ", RecordStatus.ACTIVE)).hasSize(1);
    }

    @Test
    void searchTags_deletedHousehold_isNotFound() {
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> tagService.searchTags("grp-1", null, RecordStatus.ALL))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void searchTags_noStatusAsked_readsTheLiveOnes() {
        groupExists();
        when(tagRepository.searchActive(GROUP_ID, "")).thenReturn(List.of(tag(1L, "quick")));

        // "status=" with nothing after it binds the enum to null, which the request's own default
        // never sees - so the live list has to be the fallback here too.
        assertThat(tagService.searchTags("grp-1", null, null)).hasSize(1);
    }

    @Test
    void searchTags_deletedAsked_readsTheDeletedOnes() {
        groupExists();
        when(tagRepository.searchDeleted(GROUP_ID, "qui")).thenReturn(List.of(tag(2L, "quick")));

        assertThat(tagService.searchTags("grp-1", "qui", RecordStatus.DELETED)).hasSize(1);
        verify(tagRepository, never()).searchActive(any(), any());
    }

    @Test
    void searchTags_allAsked_readsEveryRow() {
        groupExists();
        when(tagRepository.searchAll(GROUP_ID, "")).thenReturn(List.of(tag(1L, "quick"), tag(2L, "slow")));

        // What the activity trail's picker reads: a deleted tag still has a history, so it has to
        // be namable alongside the live ones.
        assertThat(tagService.searchTags("grp-1", null, RecordStatus.ALL)).hasSize(2);
    }

    @Test
    void createTag_newName_insertsIt() {
        groupExists();
        when(tagRepository.findByGroupAndName(GROUP_ID, "quick")).thenReturn(Optional.empty());
        savesWhatItIsGiven();

        tagService.createTag(createRequest("quick"));

        assertThat(saved().getIdTag()).isNull();
        assertThat(saved().getIsActive()).isTrue();
        // Addressed by uid from here on, so the row cannot be inserted without one: the column is
        // NOT NULL and nothing else ever fills it in.
        assertThat(saved().getUid()).isNotBlank();
    }

    @Test
    void createTag_nameNormalised_beforeItIsStored() {
        groupExists();
        when(tagRepository.findByGroupAndName(GROUP_ID, "deep clean")).thenReturn(Optional.empty());
        savesWhatItIsGiven();

        tagService.createTag(createRequest(" deep   clean "));

        assertThat(saved().getName()).isEqualTo("deep clean");
    }

    @Test
    void createTag_nameInUse_isRefused() {
        groupExists();
        when(tagRepository.findByGroupAndName(GROUP_ID, "quick")).thenReturn(Optional.of(tag(1L, "quick")));

        assertThatThrownBy(() -> tagService.createTag(createRequest("quick")))
                .isInstanceOf(DuplicateResourceException.class);
    }

    @Test
    void createTag_nameHeldByADeletedOne_revivesThatRow() {
        groupExists();
        Tag deleted = tag(1L, "quick");
        deleted.setIsActive(false);
        when(tagRepository.findByGroupAndName(GROUP_ID, "quick")).thenReturn(Optional.of(deleted));
        savesWhatItIsGiven();

        tagService.createTag(createRequest("quick"));

        // The same label coming back, with whatever it was already attached to - and under the
        // uid it already had, so a client addressing it before the delete still can.
        assertThat(saved().getIdTag()).isEqualTo(1L);
        assertThat(saved().getIsActive()).isTrue();
        assertThat(saved().getUid()).isEqualTo(UID);
    }

    @Test
    void updateTag_keepingItsOwnName_isAllowed() {
        when(tagRepository.findByUidAndIsActiveTrue(UID)).thenReturn(Optional.of(tag(1L, "quick")));
        when(tagRepository.findByGroupAndName(GROUP_ID, "quick")).thenReturn(Optional.of(tag(1L, "quick")));
        savesWhatItIsGiven();

        // Its own name back is no rename, so no membership is looked up at all.
        assertThat(tagService.updateTag(UID, updateRequest("quick"), CALLER_USER_ID).getName())
                .isEqualTo("quick");
    }

    @Test
    void updateTag_nameOfAnother_isRefused() {
        when(tagRepository.findByUidAndIsActiveTrue(UID)).thenReturn(Optional.of(tag(1L, "quick")));
        when(tagRepository.findByGroupAndName(GROUP_ID, "weekly")).thenReturn(Optional.of(tag(2L, "weekly")));
        callerIs(GroupRole.GROUP_ADMIN);

        assertThatThrownBy(() -> tagService.updateTag(UID, updateRequest("weekly"), CALLER_USER_ID))
                .isInstanceOf(DuplicateResourceException.class);
        verify(tagRepository, never()).save(any());
    }

    @Test
    void updateTag_deleted_isNotFound() {
        when(tagRepository.findByUidAndIsActiveTrue(UID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> tagService.updateTag(UID, updateRequest("weekly"), CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void updateTag_colorByAPlainMember_isApplied() {
        when(tagRepository.findByUidAndIsActiveTrue(UID)).thenReturn(Optional.of(tag(1L, "quick")));
        when(tagRepository.findByGroupAndName(GROUP_ID, "quick")).thenReturn(Optional.of(tag(1L, "quick")));
        savesWhatItIsGiven();
        TagUpdateRequest r = updateRequest("quick");
        r.setColor("#2ECC71");

        // A color is presentational, and the member who added the label should be able to
        // pick one without finding an admin.
        assertThat(tagService.updateTag(UID, r, CALLER_USER_ID).getColor()).isEqualTo("#2ECC71");
    }

    @Test
    void updateTag_renameByAPlainMember_isRefused() {
        when(tagRepository.findByUidAndIsActiveTrue(UID)).thenReturn(Optional.of(tag(1L, "quick")));
        callerIs(GroupRole.GROUP_MEMBER);

        // The name is what every other member reads off their own tasks.
        assertThatThrownBy(() -> tagService.updateTag(UID, updateRequest("weekly"), CALLER_USER_ID))
                .isInstanceOf(AccessDeniedException.class);
        verify(tagRepository, never()).save(any());
    }

    @Test
    void updateTag_renameByTheHouseholdAdmin_isApplied() {
        when(tagRepository.findByUidAndIsActiveTrue(UID)).thenReturn(Optional.of(tag(1L, "quick")));
        when(tagRepository.findByGroupAndName(GROUP_ID, "weekly")).thenReturn(Optional.empty());
        callerIs(GroupRole.GROUP_ADMIN);
        savesWhatItIsGiven();

        assertThat(tagService.updateTag(UID, updateRequest("weekly"), CALLER_USER_ID).getName())
                .isEqualTo("weekly");
    }

    @Test
    void updateTag_changingOnlyTheCase_countsAsARename() {
        when(tagRepository.findByUidAndIsActiveTrue(UID)).thenReturn(Optional.of(tag(1L, "quick")));
        callerIs(GroupRole.GROUP_MEMBER);

        // The stored spelling is the one the household sees, so a member cannot restyle it.
        assertThatThrownBy(() -> tagService.updateTag(UID, updateRequest("QUICK"), CALLER_USER_ID))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void updateTag_renameByAnAdminWhoHasLeft_isRefused() {
        when(tagRepository.findByUidAndIsActiveTrue(UID)).thenReturn(Optional.of(tag(1L, "quick")));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(CALLER_USER_ID, GROUP_ID))
                .thenReturn(Optional.of(GroupMember.builder().idGroupMember(4L)
                        .role(GroupRole.GROUP_ADMIN).isActive(false).group(group()).build()));

        // Unreachable through the endpoint, whose resolver already demands an active
        // membership - asserted so the service does not rely on that from a future caller.
        assertThatThrownBy(() -> tagService.updateTag(UID, updateRequest("weekly"), CALLER_USER_ID))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void deleteTag_marksItInactive() {
        when(tagRepository.findByUidAndIsActiveTrue(UID)).thenReturn(Optional.of(tag(1L, "quick")));

        tagService.deleteTag(UID);

        // No usage check, unlike a category: a tag is a loose label, so the tasks carrying it just
        // stop showing it.
        assertThat(saved().getIsActive()).isFalse();
        verify(auditLogService).recordEvent(eq(AuditEntityType.TAG), eq(1L),
                eq(AuditAction.DELETE), any(), any());
    }

    @Test
    void deleteTag_alreadyDeleted_isNotFound() {
        when(tagRepository.findByUidAndIsActiveTrue(UID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> tagService.deleteTag(UID))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
