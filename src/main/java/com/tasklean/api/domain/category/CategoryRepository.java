package com.tasklean.api.domain.category;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/** Data access for task categories. */
@Repository
public interface CategoryRepository extends JpaRepository<Category, Long> {

    /**
     * One live category by uid, for every path that answers with it or changes it.
     *
     * @param uid the category's public UID
     * @return the category, or empty if it does not exist or has been deleted
     */
    // The response names the household by uid, which is not an id and so is not served by the
    // proxy. The unfiltered lookup below stays graph-free, reading the group id alone.
    @EntityGraph(attributePaths = "group")
    Optional<Category> findByUidAndIsActiveTrue(String uid);

    /**
     * One category by uid, deleted or not, for the authorization resolver and the audit trail.
     *
     * @param uid the category's public UID
     * @return the category, or empty if nothing has that UID
     */
    Optional<Category> findByUid(String uid);

    /**
     * A household's live categories, ordered by name.
     *
     * @param groupId the group id
     * @return the categories
     */
    @EntityGraph(attributePaths = "group")
    List<Category> findByGroupIdGroupAndIsActiveTrueOrderByName(Long groupId);

    /**
     * A household's deleted categories, ordered by name.
     *
     * @param groupId the group id
     * @return the categories
     */
    @EntityGraph(attributePaths = "group")
    List<Category> findByGroupIdGroupAndIsActiveFalseOrderByName(Long groupId);

    /**
     * Every category a household has ever had, deleted or not, ordered by name.
     *
     * @param groupId the group id
     * @return the categories
     */
    // Three typed finders rather than one taking the flag: a derived query cannot express "either
    // value" without a parameter the database would have to compare the column against itself.
    @EntityGraph(attributePaths = "group")
    List<Category> findByGroupIdGroupOrderByName(Long groupId);

    /**
     * One category of a household by name, matched case-insensitively and <strong>including a
     * deleted one</strong>. Both halves matter: the unique index ignores case, so a differently
     * cased name is the same name, and it covers deleted rows, so a name that looks free is not —
     * which is why re-creating a deleted category revives it rather than inserting a twin.
     *
     * @param groupId the group id
     * @param name    the name to match
     * @return the category, if the household has ever had one by that name
     */
    @Query("select c from Category c where c.group.idGroup = :groupId and lower(c.name) = lower(:name)")
    Optional<Category> findByGroupAndName(Long groupId, String name);
}
