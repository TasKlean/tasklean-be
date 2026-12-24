package com.tasklean.api.domain.group;

import com.tasklean.api.auth.jwt.AuthPrincipal;
import com.tasklean.api.common.ApiResponse;
import com.tasklean.api.domain.category.CategoryService;
import com.tasklean.api.domain.category.dto.CategoryQueryRequest;
import com.tasklean.api.domain.category.dto.CategoryResponse;
import com.tasklean.api.domain.group.dto.GroupRequest;
import com.tasklean.api.domain.group.dto.GroupResponse;
import com.tasklean.api.domain.group.dto.JoinGroupRequest;
import com.tasklean.api.domain.group.dto.MyGroupFilterRequest;
import com.tasklean.api.domain.group.dto.MyGroupResponse;
import com.tasklean.api.domain.groupmember.GroupMemberService;
import com.tasklean.api.domain.tag.TagService;
import com.tasklean.api.domain.tag.dto.TagQueryRequest;
import com.tasklean.api.domain.tag.dto.TagResponse;
import com.tasklean.api.domain.task.TaskService;
import com.tasklean.api.domain.taskstats.TaskStatsService;
import com.tasklean.api.domain.taskstats.dto.TaskStatsQueryRequest;
import com.tasklean.api.domain.taskstats.dto.TaskStatsResponse;
import com.tasklean.api.domain.task.dto.TaskBoardFilterRequest;
import com.tasklean.api.domain.task.dto.TaskBoardPage;
import com.tasklean.api.domain.task.dto.TaskNameQueryRequest;
import com.tasklean.api.domain.task.dto.TaskNameResponse;
import com.tasklean.api.domain.groupmember.dto.GroupMemberQueryRequest;
import com.tasklean.api.domain.groupmember.dto.GroupMemberResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * REST endpoints for groups (households) — create, fetch, list the caller's own, list all
 * (admin), list a group's members, join by invite code, update, and delete.
 */
@Tag(name = "Groups", description = "Households: create one, discover your own, join by invite code, rotate the code, update and delete.")
@RestController
@RequestMapping("/api/groups")
@RequiredArgsConstructor
public class GroupController {

    private final GroupService groupService;
    // A group's members are part of the group resource; the individual membership is managed
    // through its own /api/group-members endpoints.
    private final GroupMemberService groupMemberService;
    private final CategoryService categoryService;
    private final TagService tagService;
    private final TaskService taskService;
    private final TaskStatsService taskStatsService;

    /**
     * Creates a group. Any authenticated user; the creator becomes the group's first admin.
     *
     * @param request   the group details (name, description, photo)
     * @param principal the authenticated caller
     * @return {@code 201 Created} with the created group
     */
    @PreAuthorize("isAuthenticated()")
    @PostMapping
    public ResponseEntity<ApiResponse<GroupResponse>> createGroup(
            @Valid @RequestBody GroupRequest request, @AuthenticationPrincipal AuthPrincipal principal) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(groupService.createGroup(request, principal.userId())));
    }

    /**
     * Joins the caller to a group by redeeming its invite code. Any authenticated user — holding a
     * valid code is the authorization.
     *
     * @param request   the invite code being redeemed
     * @param principal the authenticated caller
     * @return {@code 200 OK} with the joined group and the caller's role in it
     */
    @PreAuthorize("isAuthenticated()")
    @PostMapping("/join")
    public ResponseEntity<ApiResponse<MyGroupResponse>> joinGroup(
            @Valid @RequestBody JoinGroupRequest request, @AuthenticationPrincipal AuthPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(
                groupService.joinByInviteCode(request.getInviteCode(), principal.userId())));
    }

    /**
     * Lists the groups the caller is an active member of, each with the caller's own role in it.
     * Narrowed and ordered by the query parameters; sent without any, the whole list comes back
     * ordered by name.
     *
     * @param filter    an optional search string, the roles to keep and the ordering to apply
     * @param principal the authenticated caller
     * @return {@code 200 OK} with the caller's groups
     */
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/mine")
    public ResponseEntity<ApiResponse<List<MyGroupResponse>>> getMyGroups(
            @Valid @ParameterObject MyGroupFilterRequest filter,
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(groupService.getMyGroups(principal.userId(), filter)));
    }

    /**
     * Fetches a group by public UID.
     *
     * @param uid       the group's public UID
     * @param principal the authenticated caller, whose group role decides whether the invite code
     *                  is included
     * @return {@code 200 OK} with the group
     */
    @PreAuthorize("hasRole('ADMIN') or @groupSecurity.isMember(#uid)")
    @GetMapping("/{uid}")
    public ResponseEntity<ApiResponse<GroupResponse>> getGroup(
            @PathVariable String uid, @AuthenticationPrincipal AuthPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(groupService.getGroupByUid(uid, principal.userId())));
    }

    /**
     * Lists all groups.
     *
     * @return {@code 200 OK} with the groups
     */
    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping
    public ResponseEntity<ApiResponse<List<GroupResponse>>> getAllGroups() {
        return ResponseEntity.ok(ApiResponse.success(groupService.getAllGroups()));
    }

    /**
     * Updates a group. A {@code photoUid} is accepted only if it is the caller's own uploaded
     * image for this group and its object matches what was signed for; sending none clears it.
     *
     * @param uid       the group's public UID
     * @param request   the new group details
     * @param principal the authenticated caller
     * @return {@code 200 OK} with the updated group
     */
    @PreAuthorize("hasRole('SUPER_ADMIN') or @groupSecurity.isAdmin(#uid)")
    @PutMapping("/{uid}")
    public ResponseEntity<ApiResponse<GroupResponse>> updateGroup(
            @PathVariable String uid, @Valid @RequestBody GroupRequest request,
            @AuthenticationPrincipal AuthPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(
                groupService.updateGroup(uid, request, principal.userId())));
    }

    /**
     * Issues a new invite code for a group, invalidating the previous one. Not idempotent — each
     * call produces a different code.
     *
     * @param uid       the group's public UID
     * @param principal the authenticated caller
     * @return {@code 200 OK} with the group and its new invite code
     */
    @PreAuthorize("hasRole('SUPER_ADMIN') or @groupSecurity.isAdmin(#uid)")
    @PostMapping("/{uid}/invite-code")
    public ResponseEntity<ApiResponse<GroupResponse>> rotateInviteCode(
            @PathVariable String uid, @AuthenticationPrincipal AuthPrincipal principal) {
        return ResponseEntity.ok(
                ApiResponse.success(groupService.rotateInviteCode(uid, principal.userId())));
    }

    /**
     * Lists a group's members, each with the user behind the membership. By default the people
     * currently in the group; {@code status} also reaches the ones who have left, since a
     * membership is deactivated rather than deleted.
     *
     * @param uid   the group's public UID
     * @param query which memberships to return
     * @return {@code 200 OK} with the group's members
     */
    // The gate is membership of the group, whichever memberships are asked for - and it resolves
    // the caller's *active* membership, so leaving a group does not leave its roster readable.
    @PreAuthorize("hasRole('ADMIN') or @groupSecurity.isMember(#uid)")
    @GetMapping("/{uid}/members")
    public ResponseEntity<ApiResponse<List<GroupMemberResponse>>> getMembers(
            @PathVariable String uid,
            @Valid @ParameterObject GroupMemberQueryRequest query) {
        return ResponseEntity.ok(ApiResponse.success(groupMemberService.getMembers(uid, query.getStatus())));
    }

    /**
     * Lists a household's categories, ordered by name. By default the live ones; {@code status}
     * also reaches the deleted ones, since a category is deactivated rather than removed and its
     * name is what labels an audit entry about it.
     *
     * @param uid   the group's public UID
     * @param query which categories to return
     * @return {@code 200 OK} with the household's categories
     */
    // Member-only, platform admins included, matching the item endpoints: a household's
    // filing system says what it does and when, which is the household's business.
    @PreAuthorize("@groupSecurity.isMember(#uid)")
    @GetMapping("/{uid}/categories")
    public ResponseEntity<ApiResponse<List<CategoryResponse>>> getCategories(
            @PathVariable String uid, @Valid @ParameterObject CategoryQueryRequest query) {
        return ResponseEntity.ok(ApiResponse.success(
                categoryService.getCategoriesByGroup(uid, query.getStatus())));
    }

    /**
     * Lists a household's tags, ordered by name and optionally narrowed by a search - this is
     * what the frontend suggests from as a member types a label.
     *
     * @param uid   the group's public UID
     * @param query the text to match and which tags to return
     * @return {@code 200 OK} with the matching tags
     */
    @PreAuthorize("@groupSecurity.isMember(#uid)")
    @GetMapping("/{uid}/tags")
    public ResponseEntity<ApiResponse<List<TagResponse>>> getTags(
            @PathVariable String uid, @Valid @ParameterObject TagQueryRequest query) {
        return ResponseEntity.ok(ApiResponse.success(
                tagService.searchTags(uid, query.getQ(), query.getStatus())));
    }

    /**
     * Returns one page of a household's task board - its chores, narrowed and ordered by the
     * query, with the totals a client needs to render page controls.
     *
     * @param uid   the group's public UID
     * @param query which tasks to return, in what order, and which page of them
     * @return {@code 200 OK} with the matching page
     */
    @PreAuthorize("@groupSecurity.isMember(#uid)")
    @GetMapping("/{uid}/tasks")
    public ResponseEntity<ApiResponse<TaskBoardPage>> getTasks(
            @PathVariable String uid, @Valid @ParameterObject TaskBoardFilterRequest query) {
        return ResponseEntity.ok(ApiResponse.success(taskService.getBoard(uid, query)));
    }

    /**
     * Lists a household's chores by name, deleted ones included - the picker that filters the
     * household's activity trail, where a chore that is gone still has entries pointing at it.
     *
     * @param uid   the group's public UID
     * @param query the text to match, if any
     * @return {@code 200 OK} with the matching chores by name
     */
    // Its own endpoint rather than a flag on the board: the board is the household's live chores
    // with everything a card renders, and it stays that way.
    @PreAuthorize("@groupSecurity.isMember(#uid)")
    @GetMapping("/{uid}/task-names")
    public ResponseEntity<ApiResponse<List<TaskNameResponse>>> getTaskNames(
            @PathVariable String uid, @Valid @ParameterObject TaskNameQueryRequest query) {
        return ResponseEntity.ok(ApiResponse.success(taskService.getTaskNames(uid, query)));
    }

    /**
     * Returns who did how much of the housework over a window - the share. Lists the active roster,
     * so a member who did nothing appears at zero rather than dropping off.
     *
     * @param uid   the group's public UID
     * @param query the window, or empty for the current UTC week
     * @return {@code 200 OK} with one row per member and the window that was used
     */
    @PreAuthorize("@groupSecurity.isMember(#uid)")
    @GetMapping("/{uid}/task-stats")
    public ResponseEntity<ApiResponse<TaskStatsResponse>> getTaskStats(
            @PathVariable String uid, @Valid @ParameterObject TaskStatsQueryRequest query) {
        return ResponseEntity.ok(ApiResponse.success(taskStatsService.getStats(uid, query)));
    }

    /**
     * Soft-deletes a group, and with it every membership of it: the members lose access, and the
     * group's photo is released. The group and its memberships are kept as inactive rows.
     *
     * @param uid       the group's public UID
     * @param principal the authenticated caller
     * @return {@code 200 OK} with a confirmation message
     */
    @PreAuthorize("hasRole('SUPER_ADMIN') or @groupSecurity.isAdmin(#uid)")
    @DeleteMapping("/{uid}")
    public ResponseEntity<ApiResponse<Void>> deleteGroup(
            @PathVariable String uid, @AuthenticationPrincipal AuthPrincipal principal) {
        groupService.deleteGroup(uid, principal.userId());
        return ResponseEntity.ok(ApiResponse.success("Group deleted", null));
    }
}
