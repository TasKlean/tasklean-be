package com.tasklean.api.domain.auditlog;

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
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Turns the internal {@code entity_id} an audit entry stores into the identifier the API may hand
 * out. Resolved for a whole page at once - one query per entity type present, never one per row -
 * because an audit feed mixes types and the ids are the only reference the trail keeps.
 */
@Component
@RequiredArgsConstructor
class AuditEntityRefs {

    private final TaskRepository taskRepository;
    private final GroupRepository groupRepository;
    private final GroupMemberRepository groupMemberRepository;
    private final UserRepository userRepository;
    private final CategoryRepository categoryRepository;
    private final TagRepository tagRepository;

    /**
     * Resolves the external reference for every entry in a page.
     *
     * @param entries the audit entries about to be mapped
     * @return the reference per {@code (entityType, entityId)}; an entry whose target no longer
     *         exists is absent, which the response renders as no reference rather than failing
     */
    public Map<EntityKey, String> resolve(List<AuditLog> entries) {
        Map<String, Set<Long>> idsByType = entries.stream().collect(Collectors.groupingBy(
                AuditLog::getEntityType, Collectors.mapping(AuditLog::getEntityId, Collectors.toSet())));

        Map<EntityKey, String> refs = new HashMap<>();
        idsByType.forEach((type, ids) -> uidsFor(type, ids)
                .forEach((id, uid) -> refs.put(new EntityKey(type, id), uid)));
        return refs;
    }

    /**
     * Resolves one external reference back to the id the trail stores, for a caller filtering a
     * feed by a single entity.
     *
     * @param entityType the audited entity type
     * @param entityRef  the identifier the API addresses that entity by
     * @return the stored id, or empty if nothing of that type has that reference
     */
    public Optional<Long> resolveId(String entityType, String entityRef) {
        // Deliberately the unfiltered uid lookups: a soft-deleted entity still has a history, and
        // refusing to show it would hide exactly the rows that explain where it went.
        return switch (entityType) {
            case AuditEntityType.TASK -> taskRepository.findByUid(entityRef).map(Task::getIdTask);
            case AuditEntityType.GROUP -> groupRepository.findByUid(entityRef).map(Group::getIdGroup);
            case AuditEntityType.GROUP_MEMBER ->
                    groupMemberRepository.findByUid(entityRef).map(GroupMember::getIdGroupMember);
            case AuditEntityType.USER -> userRepository.findByUid(entityRef).map(User::getIdUser);
            case AuditEntityType.CATEGORY ->
                    categoryRepository.findByUid(entityRef).map(Category::getIdCategory);
            case AuditEntityType.TAG -> tagRepository.findByUid(entityRef).map(Tag::getIdTag);
            // Every type the trail carries is uid-addressed, so an unmatched one is a type this
            // version does not know - empty rather than a guess at what its reference meant.
            default -> Optional.empty();
        };
    }

    private Map<Long, String> uidsFor(String entityType, Set<Long> ids) {
        return switch (entityType) {
            case AuditEntityType.TASK ->
                    index(taskRepository.findAllById(ids), Task::getIdTask, Task::getUid);
            case AuditEntityType.GROUP ->
                    index(groupRepository.findAllById(ids), Group::getIdGroup, Group::getUid);
            case AuditEntityType.GROUP_MEMBER ->
                    index(groupMemberRepository.findAllById(ids), GroupMember::getIdGroupMember, GroupMember::getUid);
            case AuditEntityType.USER ->
                    index(userRepository.findAllById(ids), User::getIdUser, User::getUid);
            case AuditEntityType.CATEGORY ->
                    index(categoryRepository.findAllById(ids), Category::getIdCategory, Category::getUid);
            case AuditEntityType.TAG ->
                    index(tagRepository.findAllById(ids), Tag::getIdTag, Tag::getUid);
            // Looked up by the id the trail stored, so an entry written before a type had a uid
            // still resolves to the one it was given. An unknown type references nothing.
            default -> Map.of();
        };
    }

    private <T> Map<Long, String> index(Collection<T> rows, Function<T, Long> id, Function<T, String> uid) {
        return rows.stream().collect(Collectors.toMap(id, uid));
    }

    /** Identifies one audited entity: the trail is polymorphic, so the type is part of the key. */
    public record EntityKey(String entityType, Long entityId) {
    }
}
