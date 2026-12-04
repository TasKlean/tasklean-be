package com.tasklean.api.domain.auditlog;

import com.tasklean.api.domain.auditlog.dto.AuditEntityRef;
import com.tasklean.api.domain.category.Category;
import com.tasklean.api.domain.category.CategoryRepository;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupRepository;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.groupmember.GroupMemberRepository;
import com.tasklean.api.domain.tag.Tag;
import com.tasklean.api.domain.tag.TagRepository;
import com.tasklean.api.domain.task.Task;
import com.tasklean.api.domain.task.TaskRepository;
import com.tasklean.api.domain.user.User;
import com.tasklean.api.domain.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuditEntityRefsTest {

    @Mock
    private TaskRepository taskRepository;

    @Mock
    private GroupRepository groupRepository;

    @Mock
    private GroupMemberRepository groupMemberRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private CategoryRepository categoryRepository;

    @Mock
    private TagRepository tagRepository;

    @InjectMocks
    private AuditEntityRefs auditEntityRefs;

    private AuditLog entry(String entityType, Long entityId) {
        return AuditLog.builder().entityType(entityType).entityId(entityId).build();
    }

    @Test
    void resolve_entriesOfOneType_asksForEveryIdInOneQuery() {
        when(taskRepository.findAllById(Set.of(1L, 2L))).thenReturn(List.of(
                Task.builder().idTask(1L).uid("tsk-1").name("Dishes").build(),
                Task.builder().idTask(2L).uid("tsk-2").name("Bins").build()));

        Map<AuditEntityRefs.EntityKey, AuditEntityRef> refs = auditEntityRefs.resolve(
                List.of(entry(AuditEntityType.TASK, 1L), entry(AuditEntityType.TASK, 2L)));

        assertThat(refs)
                .containsEntry(new AuditEntityRefs.EntityKey(AuditEntityType.TASK, 1L),
                        new AuditEntityRef("tsk-1", "Dishes"))
                .containsEntry(new AuditEntityRefs.EntityKey(AuditEntityType.TASK, 2L),
                        new AuditEntityRef("tsk-2", "Bins"));
    }

    @Test
    void resolve_mixedTypes_queriesEachTypeOnceAndLeavesTheOthersAlone() {
        // A feed mixes types, which is the whole reason resolution is batched per type.
        when(taskRepository.findAllById(Set.of(1L))).thenReturn(List.of(Task.builder().idTask(1L).uid("tsk-1").build()));
        when(groupRepository.findAllById(Set.of(7L)))
                .thenReturn(List.of(Group.builder().idGroup(7L).uid("grp-7").name("Flat 3").build()));

        Map<AuditEntityRefs.EntityKey, AuditEntityRef> refs = auditEntityRefs.resolve(
                List.of(entry(AuditEntityType.TASK, 1L), entry(AuditEntityType.GROUP, 7L)));

        assertThat(refs).hasSize(2)
                .containsEntry(new AuditEntityRefs.EntityKey(AuditEntityType.GROUP, 7L),
                        new AuditEntityRef("grp-7", "Flat 3"));
        verify(groupMemberRepository, never()).findAllById(any());
        verify(userRepository, never()).findAllById(any());
    }

    @Test
    void resolve_membershipAndUserEntries_useTheirUidsAndNameNobody() {
        // These entries say "Member removed from group" without naming anybody, so resolving a
        // name here would publish one the trail has chosen to withhold.
        when(groupMemberRepository.findAllById(Set.of(5L))).thenReturn(List.of(GroupMember.builder()
                .idGroupMember(5L).uid("mem-5").user(User.builder().name("Ana").build()).build()));
        when(userRepository.findAllById(Set.of(3L)))
                .thenReturn(List.of(User.builder().idUser(3L).uid("usr-3").name("Ana").build()));

        Map<AuditEntityRefs.EntityKey, AuditEntityRef> refs = auditEntityRefs.resolve(
                List.of(entry(AuditEntityType.GROUP_MEMBER, 5L), entry(AuditEntityType.USER, 3L)));

        assertThat(refs)
                .containsEntry(new AuditEntityRefs.EntityKey(AuditEntityType.GROUP_MEMBER, 5L),
                        new AuditEntityRef("mem-5", null))
                .containsEntry(new AuditEntityRefs.EntityKey(AuditEntityType.USER, 3L),
                        new AuditEntityRef("usr-3", null));
    }

    @Test
    void resolve_labelEntries_useTheirUidsAndNames() {
        // Looked up by the id the trail stored, so an entry written before these had a uid still
        // resolves - the column keeps the primary key either way.
        when(categoryRepository.findAllById(Set.of(4L)))
                .thenReturn(List.of(Category.builder().idCategory(4L).uid("cat-4").name("Kitchen").build()));
        when(tagRepository.findAllById(Set.of(8L)))
                .thenReturn(List.of(Tag.builder().idTag(8L).uid("tag-8").name("quick").build()));

        Map<AuditEntityRefs.EntityKey, AuditEntityRef> refs = auditEntityRefs.resolve(List.of(
                entry(AuditEntityType.CATEGORY, 4L),
                entry(AuditEntityType.TAG, 8L)));

        assertThat(refs)
                .containsEntry(new AuditEntityRefs.EntityKey(AuditEntityType.CATEGORY, 4L),
                        new AuditEntityRef("cat-4", "Kitchen"))
                .containsEntry(new AuditEntityRefs.EntityKey(AuditEntityType.TAG, 8L),
                        new AuditEntityRef("tag-8", "quick"));
        verify(taskRepository, never()).findAllById(any());
    }

    @Test
    void resolve_targetThatNoLongerExists_isAbsentRatherThanFailing() {
        // The trail outlives what it describes - it is append-only and nothing it points at is
        // guaranteed to still be there. A missing target renders as no reference.
        when(taskRepository.findAllById(Set.of(99L))).thenReturn(List.of());

        Map<AuditEntityRefs.EntityKey, AuditEntityRef> refs = auditEntityRefs.resolve(List.of(entry(AuditEntityType.TASK, 99L)));

        assertThat(refs).isEmpty();
    }

    // --- the inbound direction: a caller's filter names an entity the way the API addresses it ---

    @Test
    void resolveId_uidAddressedType_findsTheStoredId() {
        when(taskRepository.findByUid("tsk-9")).thenReturn(Optional.of(Task.builder().idTask(42L).build()));

        assertThat(auditEntityRefs.resolveId(AuditEntityType.TASK, "tsk-9")).contains(42L);
    }

    @Test
    void resolveId_label_findsTheStoredId() {
        when(categoryRepository.findByUid("cat-4"))
                .thenReturn(Optional.of(Category.builder().idCategory(4L).build()));

        assertThat(auditEntityRefs.resolveId(AuditEntityType.CATEGORY, "cat-4")).contains(4L);
        verify(taskRepository, never()).findByUid(any());
    }

    @Test
    void resolveId_typeThisVersionDoesNotKnow_isEmpty() {
        // Every type the trail carries is uid-addressed now, so there is nothing sensible to make
        // of a reference under an unknown one - and a caller can send anything.
        assertThat(auditEntityRefs.resolveId("WHATEVER", "4")).isEmpty();
    }

    @Test
    void resolveId_referenceNamingNothing_isEmpty() {
        when(groupRepository.findByUid("grp-gone")).thenReturn(Optional.empty());

        assertThat(auditEntityRefs.resolveId(AuditEntityType.GROUP, "grp-gone")).isEmpty();
    }

    @Test
    void resolve_noEntries_queriesNothing() {
        assertThat(auditEntityRefs.resolve(List.of())).isEmpty();

        verify(taskRepository, never()).findAllById(any());
        verify(groupRepository, never()).findAllById(any());
    }
}
