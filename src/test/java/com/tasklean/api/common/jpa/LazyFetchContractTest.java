package com.tasklean.api.common.jpa;

import com.tasklean.api.domain.category.CategoryRepository;
import com.tasklean.api.domain.groupmember.GroupMemberRepository;
import com.tasklean.api.domain.notification.NotificationRepository;
import com.tasklean.api.domain.tag.TagRepository;
import com.tasklean.api.domain.task.TaskRepository;
import com.tasklean.api.domain.taskcompletion.TaskCompletionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;

import java.lang.reflect.Method;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards that every finder whose rows are mapped to a DTO reading non-id fields of an association
 * declares that association in its {@link EntityGraph}. With {@code spring.jpa.open-in-view=false}
 * a missing path is a 500 at runtime, and no mocked-repository test can catch it: a mock hands back
 * a fully built object, never a proxy.
 */
class LazyFetchContractTest {

    @Test
    void myGroupsFinder_fetchesTheGroup() throws Exception {
        // MyGroupResponse reads the group's name, description and invite code, not its id.
        assertThat(pathsOf(GroupMemberRepository.class, "findByUserIdUserAndIsActiveTrue", Long.class))
                .contains("group");
    }

    @Test
    void memberListFinder_fetchesTheUserBehindEveryAttribution() throws Exception {
        assertThat(pathsOf(GroupMemberRepository.class, "findByGroupUidAndIsActiveTrue", String.class))
                .contains("user", "addedBy.user", "removedBy.user");
    }

    @Test
    void singleMemberFinder_fetchesTheUserBehindEveryAttribution() throws Exception {
        assertThat(pathsOf(GroupMemberRepository.class, "findDetailedByUid", String.class))
                .contains("user", "addedBy.user", "removedBy.user");
    }

    @Test
    void taskFinder_fetchesTheHouseholdAndThePeople() throws Exception {
        // TaskResponse reads the group's uid and the names behind both memberships.
        // defaultAssignee among them: TaskResponse publishes the owner's name, not just an id.
        // The category too, since it is named by uid: an id alone needed no fetch at all.
        assertThat(pathsOf(TaskRepository.class, "findDetailedByUidAndIsActiveTrue", String.class))
                .contains("group", "createdBy.user", "assignedTo.user", "defaultAssignee.user",
                        "category");
    }

    @Test
    void labelFinders_fetchTheHousehold() throws Exception {
        // Both responses name the household by uid, which a proxy cannot serve.
        assertThat(pathsOf(CategoryRepository.class, "findByUidAndIsActiveTrue", String.class))
                .contains("group");
        assertThat(pathsOf(CategoryRepository.class,
                "findByGroupIdGroupAndIsActiveTrueOrderByName", Long.class)).contains("group");
        // Every status a list can be asked for feeds the same response, so each one pays the join.
        assertThat(pathsOf(CategoryRepository.class,
                "findByGroupIdGroupAndIsActiveFalseOrderByName", Long.class)).contains("group");
        assertThat(pathsOf(CategoryRepository.class,
                "findByGroupIdGroupOrderByName", Long.class)).contains("group");
        assertThat(pathsOf(TagRepository.class, "findByUidAndIsActiveTrue", String.class))
                .contains("group");
        assertThat(pathsOf(TagRepository.class, "searchActive", Long.class, String.class))
                .contains("group");
        assertThat(pathsOf(TagRepository.class, "searchDeleted", Long.class, String.class))
                .contains("group");
        assertThat(pathsOf(TagRepository.class, "searchAll", Long.class, String.class))
                .contains("group");
    }

    @Test
    void notificationFinders_fetchTheActorTheTaskAndTheGroup() throws Exception {
        // NotificationResponse names all three by uid, which a proxy cannot serve, and none of
        // the three endpoints is transactional - a missing path is a 500 on reading the list.
        assertFetches(NotificationRepository.class, "findByUserIdUserOrderByDateCreatedDesc",
                new Class<?>[]{Long.class}, "createdBy", "task", "group");
        assertFetches(NotificationRepository.class,
                "findByUserIdUserAndIsReadFalseOrderByDateCreatedDesc",
                new Class<?>[]{Long.class}, "createdBy", "task", "group");
        assertFetches(NotificationRepository.class, "findByUidAndUserIdUser",
                new Class<?>[]{String.class, Long.class}, "createdBy", "task", "group");
    }

    @Test
    void choreNameFinder_staysLean() throws Exception {
        // TaskNameResponse names nothing but the chore itself, so there is no association to
        // fetch - and nothing may be added to it that would need one, the picker being a read
        // outside any transaction.
        Method method = TaskRepository.class.getMethod("searchNames", Long.class, String.class,
                Limit.class);

        assertThat(method.getAnnotation(EntityGraph.class)).isNull();
    }

    @Test
    void taskTagFinders_fetchTheHousehold() throws Exception {
        // Both feed TagResponse inside a task's own response, and getTaskByUid is not
        // transactional - a proxy here is a 500 on reading one task.
        assertThat(pathsOf(TagRepository.class, "findActiveByTask", Long.class)).contains("group");
        assertThat(pathsOf(TagRepository.class, "findByGroupAndName", Long.class, String.class))
                .contains("group");
    }

    @Test
    void taskAuthorizationFinder_staysLean() throws Exception {
        // TaskSecurity reads the group id and the author's membership id, both served by proxies.
        Method method = TaskRepository.class.getMethod("findByUid", String.class);

        assertThat(method.getAnnotation(EntityGraph.class)).isNull();
    }

    @Test
    void labelAuthorizationFinders_stayLean() throws Exception {
        // CategorySecurity and TagSecurity read the group id alone, which a proxy serves, and the
        // audit trail reads the id behind a uid - neither pays for the join the responses need.
        assertThat(CategoryRepository.class.getMethod("findByUid", String.class)
                .getAnnotation(EntityGraph.class)).isNull();
        assertThat(TagRepository.class.getMethod("findByUid", String.class)
                .getAnnotation(EntityGraph.class)).isNull();
    }

    @Test
    void roundFinders_fetchTheChoreAndWhoeverItNames() throws Exception {
        // TaskCompletionResponse names its chore by uid and renders the member it is attributed
        // to, so both the single read and every page of a history pay those two joins.
        assertFetches(TaskCompletionRepository.class, "findDetailedByUid",
                new Class<?>[]{String.class}, "task", "attributedTo.user");
        assertFetches(TaskCompletionRepository.class, "findHistory",
                new Class<?>[]{Long.class, Limit.class}, "task", "attributedTo.user");
        assertFetches(TaskCompletionRepository.class, "findHistoryAfter",
                new Class<?>[]{Long.class, LocalDateTime.class, String.class, Limit.class},
                "task", "attributedTo.user");
    }

    @Test
    void roundAuthorizationFinder_fetchesTheChoreAndNoFurther() throws Exception {
        // The one place a resolver pays for a join: a round is a level further from the household
        // than a chore is, so leaving the task a proxy makes getGroup() a hop needing the row.
        // The household itself stays a proxy, which serves its id - fetching it would be waste.
        assertThat(pathsOf(TaskCompletionRepository.class, "findWithTaskByUid", String.class))
                .containsExactly("task");
    }

    @Test
    void roundWriteFinders_stayLean() throws Exception {
        // Both are read to be checked or written, never mapped to a response: the undo guard
        // compares uids, and the recording path reuses the row a sweep wrote off.
        assertThat(TaskCompletionRepository.class.getMethod("findLatestByTask", Long.class)
                .getAnnotation(EntityGraph.class)).isNull();
        assertThat(TaskCompletionRepository.class.getMethod(
                "findByTaskIdTaskAndDueDateAndIsActiveTrue", Long.class, LocalDateTime.class)
                .getAnnotation(EntityGraph.class)).isNull();
    }

    @Test
    void authorizationFinder_staysLean() throws Exception {
        // The counterpart rule: GroupSecurity reads ids only, so it must not pay for those joins.
        Method method = GroupMemberRepository.class.getMethod("findByUid", String.class);

        assertThat(method.getAnnotation(EntityGraph.class)).isNull();
    }

    // A declared path covers everything on the way to it: "task.group" fetches the task as well,
    // so a requirement is met by a path that equals it or continues past it.
    private void assertFetches(Class<?> repository, String method, Class<?>[] parameterTypes,
                               String... required) throws NoSuchMethodException {
        String[] declared = pathsOf(repository, method, parameterTypes);
        for (String path : required) {
            assertThat(declared)
                    .as("%s does not fetch %s", method, path)
                    .anyMatch(d -> d.equals(path) || d.startsWith(path + "."));
        }
    }

    private String[] pathsOf(Class<?> repository, String method, Class<?>... parameterTypes)
            throws NoSuchMethodException {
        EntityGraph graph = repository.getMethod(method, parameterTypes).getAnnotation(EntityGraph.class);
        assertThat(graph).as("%s is missing @EntityGraph", method).isNotNull();
        return graph.attributePaths();
    }
}
