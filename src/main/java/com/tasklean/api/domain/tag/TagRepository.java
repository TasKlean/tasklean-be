package com.tasklean.api.domain.tag;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/** Data access for tags. */
@Repository
public interface TagRepository extends JpaRepository<Tag, Long> {

    /**
     * One live tag by uid, for every path that answers with it or changes it.
     *
     * @param uid the tag's public UID
     * @return the tag, or empty if it does not exist or has been deleted
     */
    // The response names the household by uid, which is not an id and so is not served by the
    // proxy. The unfiltered lookup below stays graph-free, reading the group id alone.
    @EntityGraph(attributePaths = "group")
    Optional<Tag> findByUidAndIsActiveTrue(String uid);

    /**
     * One tag by uid, deleted or not, for the authorization resolver and the audit trail.
     *
     * @param uid the tag's public UID
     * @return the tag, or empty if nothing has that UID
     */
    Optional<Tag> findByUid(String uid);

    /**
     * A household's live tags whose name contains the given text, ordered by name. The search is
     * passed as an empty string rather than omitted when a caller asks for the whole list, since
     * {@code like '%%'} matches every row and saves a second query for the unfiltered case.
     *
     * @param groupId the group id
     * @param q       the text to match anywhere in the name, or an empty string for all of them
     * @return the matching tags
     */
    @Query("""
            select t
            from Tag t
            where t.group.idGroup = :groupId and t.isActive = true
              and lower(t.name) like lower(concat('%', :q, '%'))
            order by t.name
            """)
    @EntityGraph(attributePaths = "group")
    List<Tag> searchActive(Long groupId, String q);

    /**
     * A household's deleted tags whose name contains the given text, ordered by name.
     *
     * @param groupId the group id
     * @param q       the text to match anywhere in the name, or an empty string for all of them
     * @return the matching tags
     */
    @Query("""
            select t
            from Tag t
            where t.group.idGroup = :groupId and t.isActive = false
              and lower(t.name) like lower(concat('%', :q, '%'))
            order by t.name
            """)
    @EntityGraph(attributePaths = "group")
    List<Tag> searchDeleted(Long groupId, String q);

    /**
     * Every tag a household has ever had whose name contains the given text, deleted or not,
     * ordered by name.
     *
     * @param groupId the group id
     * @param q       the text to match anywhere in the name, or an empty string for all of them
     * @return the matching tags
     */
    // Three statements rather than one guarding on a status parameter: the flag is a column test
    // either way, and a query that compares it against itself cannot use an index.
    @Query("""
            select t
            from Tag t
            where t.group.idGroup = :groupId
              and lower(t.name) like lower(concat('%', :q, '%'))
            order by t.name
            """)
    @EntityGraph(attributePaths = "group")
    List<Tag> searchAll(Long groupId, String q);

    /**
     * One tag of a household by name, matched case-insensitively and <strong>including a deleted
     * one</strong> — the same rule as categories, and the reason a member typing "kitchen" where
     * "Kitchen" exists lands on the tag that is already there.
     *
     * @param groupId the group id
     * @param name    the name to match
     * @return the tag, if the household has ever had one by that name
     */
    // Fetched because what this returns is answered with, not just counted: a tag resolved from a
    // name typed onto a task is mapped straight into that response, which names the household.
    @EntityGraph(attributePaths = "group")
    @Query("select t from Tag t where t.group.idGroup = :groupId and lower(t.name) = lower(:name)")
    Optional<Tag> findByGroupAndName(Long groupId, String name);

    /**
     * The live tags carried by a task, ordered by name. Deleted ones are filtered out here rather
     * than having their join rows removed: a deleted tag keeps those rows so reviving the name
     * brings the label back onto everything it was on, so the task simply stops showing it.
     *
     * @param taskId the task id
     * @return the task's tags
     */
    @Query("""
            select t
            from Tag t
            join TaskTag tt on tt.tag = t
            where tt.task.idTask = :taskId and t.isActive = true
            order by t.name
            """)
    @EntityGraph(attributePaths = "group")
    List<Tag> findActiveByTask(Long taskId);
}
