package com.tasklean.api.domain.group.dto;

import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.groupmember.GroupRole;
import lombok.*;

import java.time.LocalDateTime;

/**
 * A group as seen by one of its members, carrying that member's own role so a client can decide
 * which admin controls to show. The invite code is present only for a group admin.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class MyGroupResponse {

    private String uid;
    private String name;
    private String description;
    private String photoUid;
    private String inviteCode;
    private GroupRole myRole;

    /** The group's own clock, so the board needs no second read to say what the group will see. */
    private String timeZone;

    /**
     * The caller's own membership uid in this household - what the task board filters by and what
     * an assignee is set to, so a client can answer "mine" without first reading the roster.
     */
    private String myMemberUid;
    private Integer memberCount;
    private LocalDateTime dateJoined;
    private LocalDateTime dateCreated;
    private LocalDateTime dateUpdated;

    public static MyGroupResponse from(GroupMember membership, long memberCount) {
        Group group = membership.getGroup();
        boolean isAdmin = membership.getRole() == GroupRole.GROUP_ADMIN;
        return MyGroupResponse.builder()
                .uid(group.getUid())
                .name(group.getName())
                .description(group.getDescription())
                .photoUid(group.getPhotoUid())
                .timeZone(group.getTimeZone())
                // Inviting is a GROUP_ADMIN power, so only an admin is handed the code to share.
                .inviteCode(isAdmin ? group.getInviteCode() : null)
                .myRole(membership.getRole())
                .myMemberUid(membership.getUid())
                .memberCount((int) memberCount)
                .dateJoined(membership.getDateJoined())
                .dateCreated(group.getDateCreated())
                .dateUpdated(group.getDateUpdated())
                .build();
    }
}
