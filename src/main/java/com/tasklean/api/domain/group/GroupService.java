package com.tasklean.api.domain.group;

import com.tasklean.api.common.ErrorMessages;
import com.tasklean.api.common.exception.BusinessRuleException;
import com.tasklean.api.common.exception.InvalidRequestException;
import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.domain.auditlog.AuditAction;
import com.tasklean.api.domain.auditlog.AuditChanges;
import com.tasklean.api.domain.auditlog.AuditEntityType;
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
import com.tasklean.api.domain.task.TaskTimeZoneShift;
import com.tasklean.api.domain.upload.UploadService;
import com.tasklean.api.domain.user.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Manages groups (households) — lookup by UID, listing, creation, updates, and
 * soft-deletion, plus joining a group by redeeming its invite code. Each group is issued a
 * unique invite code on creation.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GroupService {

    private final GroupRepository groupRepository;
    private final GroupMemberRepository groupMemberRepository;
    private final GroupMemberService groupMemberService;
    private final UserRepository userRepository;
    private final AuditLogService auditLogService;
    private final UploadService uploadService;
    private final GroupNotifications groupNotifications;
    private final MyGroupFilter myGroupFilter;
    private final TaskTimeZoneShift taskTimeZoneShift;
    private final Clock clock;

    /**
     * Returns a group by its public UID, as seen by the given caller. A member also gets their own
     * role back, and an admin the invite code.
     *
     * @param uid          the group's public UID
     * @param callerUserId the id of the authenticated caller
     * @return the group
     * @throws ResourceNotFoundException if no active group has that UID
     */
    public GroupResponse getGroupByUid(String uid, Long callerUserId) {
        Group group = requireActiveGroup(uid);
        long memberCount = memberCount(group);
        return activeMembership(callerUserId, group.getIdGroup())
                .map(m -> GroupResponse.forMember(group, m, memberCount))
                .orElseGet(() -> GroupResponse.from(group, memberCount));
    }

    /**
     * Returns all groups, without invite codes — this is a platform-admin listing, and staff have
     * no reason to hold the codes that let someone join a household.
     *
     * @return all groups
     */
    public List<GroupResponse> getAllGroups() {
        List<Group> groups = groupRepository.findAll();
        Map<Long, Long> counts = memberCounts(groups.stream().map(Group::getIdGroup).toList());
        return groups.stream()
                .map(g -> GroupResponse.from(g, counts.getOrDefault(g.getIdGroup(), 0L)))
                .toList();
    }

    /**
     * Returns the groups the given user is an active member of, each carrying that user's own role
     * in the group. This is how a normal user discovers their own households.
     *
     * @param userId the id of the authenticated user
     * @param filter what the caller asked the list to be narrowed and ordered by
     * @return the user's active memberships as group summaries, narrowed and ordered as asked
     */
    public List<MyGroupResponse> getMyGroups(Long userId, MyGroupFilterRequest filter) {
        List<GroupMember> memberships = groupMemberRepository.findByUserIdUserAndIsActiveTrue(userId).stream()
                // A membership can outlive its group's soft-deletion, so filter on the group too.
                .filter(m -> Boolean.TRUE.equals(m.getGroup().getIsActive()))
                .toList();
        Map<Long, Long> counts = memberCounts(
                memberships.stream().map(m -> m.getGroup().getIdGroup()).toList());
        List<MyGroupResponse> groups = memberships.stream()
                .map(m -> MyGroupResponse.from(m, counts.getOrDefault(m.getGroup().getIdGroup(), 0L)))
                .toList();

        // After the counts are attached, not before: one of the orderings is by member count.
        return myGroupFilter.apply(groups, filter);
    }

    /**
     * Creates a group with a generated UID and a unique invite code, and adds the creator as
     * its first {@code GROUP_ADMIN}.
     *
     * @param request       the group details (name and description; a photo is set afterwards)
     * @param creatorUserId the id of the authenticated user creating the group
     * @return the created group
     * @throws InvalidRequestException if a photo is sent, which the group must exist to accept
     */
    @Transactional
    public GroupResponse createGroup(GroupRequest request, Long creatorUserId) {
        // An upload names the group it is for, so one cannot exist before the group does.
        if (request.getPhotoUid() != null) {
            throw new InvalidRequestException(ErrorMessages.PHOTO_NEEDS_AN_EXISTING_GROUP);
        }

        Group group = Group.builder()
                .uid(UUID.randomUUID().toString())
                .name(request.getName())
                .description(request.getDescription())
                .timeZone(request.getTimeZone())
                .inviteCode(generateInviteCode())
                .isActive(true)
                .build();
        Group saved = groupRepository.save(group);
        log.info("Group created: uid={}", saved.getUid());
        auditLogService.recordEvent(AuditEntityType.GROUP, saved.getIdGroup(), AuditAction.CREATE,
                auditMessage(saved.getName(), "created"), saved);

        // The creator is the group's first admin.
        GroupMember creator = GroupMember.builder()
                .uid(UUID.randomUUID().toString())
                .user(userRepository.getReferenceById(creatorUserId))
                .group(saved)
                .role(GroupRole.GROUP_ADMIN)
                .isActive(true)
                .dateJoined(LocalDateTime.now(clock))
                .build();
        GroupMember savedMember = groupMemberRepository.save(creator);

        auditLogService.recordEvent(AuditEntityType.GROUP_MEMBER, savedMember.getIdGroupMember(),
                AuditAction.MEMBER_ADDED, "Creator added as group admin", saved);

        // The creator is the group's admin, so they get the invite code straight away to share.
        return GroupResponse.forMember(saved, savedMember, 1);
    }

    /**
     * Joins the caller to the group holding the given invite code, as a {@code GROUP_MEMBER}.
     * A user who previously left has their existing membership reactivated rather than duplicated,
     * and does not regain any admin role they once held.
     *
     * @param inviteCode the invite code being redeemed (case-insensitive)
     * @param userId     the id of the authenticated user joining
     * @return the joined group, with the caller's role in it
     * @throws ResourceNotFoundException if no active group holds that invite code
     * @throws BusinessRuleException     if the caller is already an active member
     */
    @Transactional
    public MyGroupResponse joinByInviteCode(String inviteCode, Long userId) {
        // Codes are generated uppercase; accept whatever casing the user typed or pasted.
        String normalized = inviteCode.trim().toUpperCase();
        Group group = groupRepository.findByInviteCode(normalized)
                .filter(g -> Boolean.TRUE.equals(g.getIsActive()))
                // Same error for an unknown and a soft-deleted group
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.INVALID_INVITE_CODE));

        Optional<GroupMember> previous =
                groupMemberRepository.findByUserIdUserAndGroupIdGroup(userId, group.getIdGroup());
        boolean readmitted = previous.isPresent();
        GroupMember membership = previous
                .map(this::rejoin)
                .orElseGet(() -> GroupMember.builder()
                        .uid(UUID.randomUUID().toString())
                        .user(userRepository.getReferenceById(userId))
                        .group(group)
                        .role(GroupRole.GROUP_MEMBER)
                        .isActive(true)
                        .dateJoined(LocalDateTime.now(clock))
                        .build());

        GroupMember saved = groupMemberRepository.save(membership);
        log.info("User joined group via invite code: groupUid={} memberUid={}",
                group.getUid(), saved.getUid());
        auditLogService.recordEvent(AuditEntityType.GROUP_MEMBER, saved.getIdGroupMember(),
                AuditAction.MEMBER_ADDED, "Member joined via invite code", group);
        // Readmission is the same act from the group's side whoever started it, so a code used by
        // a former member reads as readmission here exactly as an admin adding them back does.
        // Either way the joiner is the actor and hears nothing; the group does.
        if (readmitted) {
            groupNotifications.memberReadmitted(saved, saved);
        } else {
            groupNotifications.memberJoined(saved);
        }
        return MyGroupResponse.from(saved, memberCount(group));
    }

    // Reactivates a membership the user previously left. The unique (user_id, group_id) constraint
    // rules out a second row, and rejoining must not restore a role they held before leaving.
    private GroupMember rejoin(GroupMember existing) {
        if (Boolean.TRUE.equals(existing.getIsActive())) {
            throw new BusinessRuleException(ErrorMessages.ALREADY_GROUP_MEMBER);
        }
        existing.setIsActive(true);
        existing.setRole(GroupRole.GROUP_MEMBER);
        existing.setDateJoined(LocalDateTime.now(clock));
        existing.setDateLeft(null);
        existing.setRemovedBy(null);
        return existing;
    }

    /**
     * Updates a group's name, description, photo and time zone. A photo uid is only accepted once
     * its object has been checked against what was signed for; sending none clears the picture.
     * Correcting the zone optionally rewrites every outstanding due moment so each task keeps the
     * time of day it reads at, which {@code keepTaskTimes} asks for.
     *
     * @param uid          the group's public UID
     * @param request      the new group details
     * @param callerUserId the id of the authenticated caller
     * @return the updated group
     * @throws ResourceNotFoundException if no active group has that UID
     * @throws InvalidRequestException   if the photo is not this caller's usable upload for it
     */
    @Transactional
    public GroupResponse updateGroup(String uid, GroupRequest request, Long callerUserId) {
        // Locked rather than read: correcting the zone converts every task's due moment, so two
        // admins correcting at once would each read the old zone and shift by their own delta.
        Group group = groupRepository.findForUpdateByUid(uid)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.GROUP_NOT_FOUND));
        // Read before the tracked sets, which apply the new zone in place and leave nothing to
        // convert the stored moments from.
        String previousZone = group.getTimeZone();
        // Resolved before the tracked sets so the old uid is still readable as the previous value.
        String photoUid = uploadService.attachGroupPhoto(request.getPhotoUid(), group, callerUserId);
        AuditChanges changes = AuditChanges.create()
                .set("name", group::getName, group::setName, request.getName())
                .set("description", group::getDescription, group::setDescription, request.getDescription())
                .set("photoUid", group::getPhotoUid, group::setPhotoUid, photoUid)
                // Values shown, unlike the name and description beside it: a zone is a
                // presentational token meaningless out of context, not text a person wrote.
                .setVisible("timeZone", group::getTimeZone, group::setTimeZone,
                        request.getTimeZone());
        Group saved = groupRepository.save(group);
        if (!previousZone.equals(saved.getTimeZone())) {
            boolean keepTimes = Boolean.TRUE.equals(request.getKeepTaskTimes());
            // Keeping the times of day needs no work at all: a due date is stored as the day and
            // time somebody typed, so it already reads the same on the new zone. Keeping the
            // moments is what costs a rewrite, and is what an absent flag asks for.
            if (!keepTimes) {
                taskTimeZoneShift.keepMoments(saved, previousZone);
            }
            // The instruction, not a count: a request field and a flag, which is what the trail
            // keeps values for. Without it nothing afterwards can say why a task's time moved.
            changes.value("keepTaskTimes", keepTimes);
        }
        auditLogService.recordEvent(AuditEntityType.GROUP, saved.getIdGroup(), AuditAction.UPDATE,
                auditMessage(saved.getName(), "updated"), saved, changes);
        groupNotifications.groupUpdated(saved,
                activeMembership(callerUserId, saved.getIdGroup()).orElse(null), changes.fields());
        // Only a group admin (or SUPER_ADMIN) can reach this endpoint, so the code is safe to return.
        return GroupResponse.forAdmin(saved, memberCount(saved));
    }

    /**
     * Issues a new invite code for a group, invalidating the previous one. Used when a code has
     * leaked or been shared too widely — anyone holding the old code can no longer join.
     *
     * @param uid          the group's public UID
     * @param callerUserId the acting user, named as the actor on the notification when they are a
     *                     member of the group themselves
     * @return the group with its new invite code
     * @throws ResourceNotFoundException if no active group has that UID
     */
    @Transactional
    public GroupResponse rotateInviteCode(String uid, Long callerUserId) {
        Group group = requireActiveGroup(uid);
        // The old code is still persisted, so the uniqueness check in generateInviteCode also
        // guarantees the new code differs from it.
        // Tracked by name only, and never with setVisible: the value is a join secret, and the
        // group trail it would land on is readable by every member.
        AuditChanges changes = AuditChanges.create()
                .set("inviteCode", group::getInviteCode, group::setInviteCode, generateInviteCode());
        Group saved = groupRepository.save(group);
        // Never log the code itself — it is a join secret.
        log.info("Group invite code rotated: uid={}", uid);
        auditLogService.recordEvent(AuditEntityType.GROUP, saved.getIdGroup(), AuditAction.UPDATE,
                auditMessage(saved.getName(), "invite code rotated"), saved, changes);
        groupNotifications.inviteCodeRotated(saved,
                activeMembership(callerUserId, saved.getIdGroup()).orElse(null));
        // Only a group admin (or SUPER_ADMIN) can reach this, so returning the code is safe.
        return GroupResponse.forAdmin(saved, memberCount(saved));
    }

    /**
     * Soft-deletes a group: the group itself, every active membership of it, and its photo. One
     * transaction, so a group is never left deleted with its members still in it.
     *
     * @param uid          the group's public UID
     * @param callerUserId the id of the authenticated caller, attributed as having ended the
     *                     memberships
     * @throws ResourceNotFoundException if no active group has that UID
     */
    @Transactional
    public void deleteGroup(String uid, Long callerUserId) {
        Group group = requireActiveGroup(uid);
        // Both read the group as it still stands: the cascade needs its active memberships, and
        // releasing the photo needs the uid about to be cleared. Left attached, the object would
        // belong to a group nobody can reach and no sweep would ever collect it.
        // Before the memberships end, so the hand-off is made while the group still has a roster
        // for it to resolve against. The dispatch itself happens after the commit either way.
        groupNotifications.groupDeleted(group,
                activeMembership(callerUserId, group.getIdGroup()).orElse(null));
        groupMemberService.deactivateAllForGroup(group, callerUserId);
        uploadService.releaseGroupPhoto(group);
        group.setIsActive(false);
        group.setPhotoUid(null);
        groupRepository.save(group);
        log.info("Group soft-deleted: uid={}", uid);
        auditLogService.recordEvent(AuditEntityType.GROUP, group.getIdGroup(), AuditAction.DELETE,
                auditMessage(group.getName(), "deleted"), group);
    }

    // A soft-deleted group is a 404, not a hidden row that still answers by uid. Resolving it here
    // rather than in GroupSecurity keeps a member's 404 distinct from a stranger's 403.
    private Group requireActiveGroup(String uid) {
        return groupRepository.findByUidAndIsActiveTrue(uid)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.GROUP_NOT_FOUND));
    }

    private static String auditMessage(String name, String verb) {
        return "Group \"" + name + "\" " + verb;
    }

    // Mirrors @groupSecurity's membership lookup, but resolves from an explicit user id rather than
    // the SecurityContext, so the service stays usable outside a request (jobs, tests).
    private Optional<GroupMember> activeMembership(Long userId, Long groupId) {
        if (userId == null) {
            return Optional.empty();
        }
        return groupMemberRepository.findByUserIdUserAndGroupIdGroup(userId, groupId)
                .filter(m -> Boolean.TRUE.equals(m.getIsActive()));
    }

    private long memberCount(Group group) {
        return groupMemberRepository.countByGroupIdGroupAndIsActiveTrue(group.getIdGroup());
    }

    // One aggregate query for a whole list of groups, rather than a count per group.
    private Map<Long, Long> memberCounts(List<Long> groupIds) {
        if (groupIds.isEmpty()) {
            return Map.of();
        }
        return groupMemberRepository.countActiveByGroupIds(groupIds).stream()
                .collect(Collectors.toMap(GroupMemberCount::getGroupId, GroupMemberCount::getTotal));
    }

    private String generateInviteCode() {
        String code;
        // Retry until the random 8-char code is unique across existing groups.
        do {
            code = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        } while (groupRepository.existsByInviteCode(code));
        return code;
    }
}
