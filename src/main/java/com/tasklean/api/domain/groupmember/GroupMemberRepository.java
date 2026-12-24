package com.tasklean.api.domain.groupmember;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Data access for group memberships (the user↔group join with role). */
@Repository
public interface GroupMemberRepository extends JpaRepository<GroupMember, Long> {

    /**
     * A group's active members with the account behind each one, for the notification fan-out.
     * Fetched because the dispatcher reads each recipient's uid and email, which are non-id fields
     * a proxy cannot serve — unfetched, one dispatch is a query per member of the household.
     *
     * @param groupId the group's internal id
     * @return the group's active memberships
     */
    @EntityGraph(attributePaths = "user")
    List<GroupMember> findByGroupIdGroupAndIsActiveTrue(Long groupId);

    /**
     * A group's active members with the user behind each one, and behind each attribution, already
     * loaded. The fetch is part of the query so the response maps without an open session, and the
     * list costs one query instead of one per member per hop.
     *
     * @param groupUid the group's public UID
     * @return the group's active memberships
     */
    @EntityGraph(attributePaths = {"user", "addedBy.user", "removedBy.user"})
    List<GroupMember> findByGroupUidAndIsActiveTrue(String groupUid);

    /**
     * Everybody who was ever in the group, loaded as {@link #findByGroupUidAndIsActiveTrue}. A
     * membership is deactivated rather than deleted, so this is the whole history of the household.
     *
     * @param groupUid the group's public UID
     * @return every membership of the group, active or not
     */
    @EntityGraph(attributePaths = {"user", "addedBy.user", "removedBy.user"})
    List<GroupMember> findByGroupUid(String groupUid);

    /**
     * The people who have left the group, loaded as {@link #findByGroupUidAndIsActiveTrue}.
     *
     * @param groupUid the group's public UID
     * @return the group's inactive memberships
     */
    @EntityGraph(attributePaths = {"user", "addedBy.user", "removedBy.user"})
    List<GroupMember> findByGroupUidAndIsActiveFalse(String groupUid);

    /**
     * One membership with the same associations loaded as {@link #findByGroupUidAndIsActiveTrue}.
     * Separate from {@link #findByUid} because that one also serves the authorization checks, which
     * read only ids and would pay for joins they never look at.
     *
     * @param uid the membership's public UID
     * @return the membership, or empty if none has that UID
     */
    @EntityGraph(attributePaths = {"user", "addedBy.user", "removedBy.user"})
    Optional<GroupMember> findDetailedByUid(String uid);

    /**
     * The user's active memberships with their groups already loaded, for the "my groups" list.
     * Same reason as above: the group is read for its name, not its id, so fetching it in the query
     * keeps the mapping independent of any session and turns one query per group into none.
     *
     * @param userId the user's internal id
     * @return the user's active memberships
     */
    @EntityGraph(attributePaths = "group")
    List<GroupMember> findByUserIdUserAndIsActiveTrue(Long userId);

    Optional<GroupMember> findByUserIdUserAndGroupIdGroup(Long userId, Long groupId);

    Optional<GroupMember> findByUserUidAndGroupUid(String userUid, String groupUid);

    Optional<GroupMember> findByUid(String uid);

    /**
     * One membership by uid whatever its state, with the user fetched.
     *
     * <p>For the one event that must reach a membership which has already ended. Unfiltered on
     * purpose, and fetching the user for the same reason the roster finder does - the address and
     * the name are read off it, which a proxy outside a session cannot serve.
     *
     * @param uid the membership's public uid
     * @return the membership, active or not
     */
    @EntityGraph(attributePaths = "user")
    Optional<GroupMember> findWithUserByUid(String uid);

    /**
     * An active membership by uid. The authorization resolver keeps the unfiltered lookup, so a
     * membership that has ended still proves ownership and the service is what answers 404.
     *
     * @param uid the membership's public uid
     * @return the membership, or empty if it is unknown or has ended
     */
    Optional<GroupMember> findByUidAndIsActiveTrue(String uid);

    long countByGroupIdGroupAndRoleAndIsActiveTrue(Long groupId, GroupRole role);

    long countByGroupIdGroupAndIsActiveTrue(Long groupId);

    /**
     * The households a user is an active member of, as ids. One column rather than the rows: the
     * callers of this are asking what is in reach, not who else is in it.
     *
     * @param userId the user's internal id
     * @return the group ids, in no particular order
     */
    @Query("""
            select m.group.idGroup
            from GroupMember m
            where m.user.idUser = :userId and m.isActive = true
            """)
    List<Long> findActiveGroupIds(Long userId);

    /**
     * Which of these users are active members of any of these groups. Answers "who shares a
     * household with me" for many people at once, so a page of avatars costs one query rather
     * than one each.
     *
     * @param userIds  the users being asked about; never empty, an {@code in ()} being invalid SQL
     * @param groupIds the groups to look in; never empty, for the same reason
     * @return the subset of {@code userIds} with an active membership of one of those groups
     */
    @Query("""
            select distinct m.user.idUser
            from GroupMember m
            where m.isActive = true
              and m.user.idUser in :userIds
              and m.group.idGroup in :groupIds
            """)
    List<Long> findActiveMembersOfGroups(Collection<Long> userIds, Collection<Long> groupIds);

    /**
     * A group's active memberships whose user is still a live account, oldest join first. Answers
     * everything succession needs from one query: whether anybody is left, whether an admin is
     * among them, and who inherits if not. A membership of a closed account is excluded, so an
     * admin who has since deleted their account does not count as the group's admin.
     *
     * @param groupId the group's internal id
     * @return the surviving memberships, ordered by {@code dateJoined} then id
     */
    @Query("""
            select m
            from GroupMember m
            where m.group.idGroup = :groupId
              and m.isActive = true and m.user.isActive = true
            order by m.dateJoined asc, m.idGroupMember asc
            """)
    List<GroupMember> findSurvivingMemberships(Long groupId);

    /**
     * Active member counts for several groups at once, so a list of groups costs one query
     * instead of one per group.
     *
     * @param groupIds the group ids to count members for
     * @return one row per group that has at least one active member
     */
    @Query("""
            select m.group.idGroup as groupId, count(m) as total
            from GroupMember m
            where m.isActive = true and m.group.idGroup in :groupIds
            group by m.group.idGroup
            """)
    List<GroupMemberCount> countActiveByGroupIds(Collection<Long> groupIds);

    /** One group's active member count, as returned by {@link #countActiveByGroupIds}. */
    interface GroupMemberCount {
        Long getGroupId();

        Long getTotal();
    }
}
