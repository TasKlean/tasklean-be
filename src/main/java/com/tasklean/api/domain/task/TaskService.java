package com.tasklean.api.domain.task;

import com.tasklean.api.common.ErrorMessages;
import com.tasklean.api.common.ErrorCodes;
import com.tasklean.api.common.exception.BusinessRuleException;
import com.tasklean.api.common.exception.InvalidRequestException;
import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.domain.auditlog.AuditAction;
import com.tasklean.api.domain.auditlog.AuditChanges;
import com.tasklean.api.domain.auditlog.AuditEntityType;
import com.tasklean.api.domain.auditlog.AuditLogService;
import com.tasklean.api.domain.upload.PhotoUrls;
import com.tasklean.api.domain.upload.UploadService;
import com.tasklean.api.domain.category.Category;
import com.tasklean.api.domain.category.CategoryRepository;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupRepository;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.groupmember.GroupMemberRepository;
import com.tasklean.api.domain.tag.Tag;
import com.tasklean.api.domain.tag.TagRepository;
import com.tasklean.api.domain.tag.TagResolver;
import com.tasklean.api.domain.tag.TaskTag;
import com.tasklean.api.domain.tag.TaskTagRepository;
import com.tasklean.api.domain.task.dto.AssignTaskRequest;
import com.tasklean.api.domain.task.dto.TaskBoardFilterRequest;
import com.tasklean.api.domain.task.dto.TaskBoardPage;
import com.tasklean.api.domain.task.dto.TaskCreateRequest;
import com.tasklean.api.domain.task.dto.TaskNameQueryRequest;
import com.tasklean.api.domain.task.dto.TaskNameResponse;
import com.tasklean.api.domain.task.dto.TaskResponse;
import com.tasklean.api.domain.task.dto.TaskUpdateRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Manages the tasks of a household — creating one, editing it, retiring it and ending it. The
 * board that lists them, and completing one, live elsewhere.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskService {

    // The audit field name, spelled as the request DTO does, for every path that moves an assignee.
    private static final String ASSIGNED_TO_UID = "assignedToUid";

    private final TaskRepository taskRepository;
    private final GroupRepository groupRepository;
    private final GroupMemberRepository groupMemberRepository;
    private final TaskNotifications taskNotifications;
    private final CategoryRepository categoryRepository;
    private final TagRepository tagRepository;
    private final TaskTagRepository taskTagRepository;
    private final TagResolver tagResolver;
    private final TaskBoardFilter taskBoardFilter;
    private final RecurrenceSchedule recurrenceSchedule;
    private final DueDateRule dueDateRule;
    private final AuditLogService auditLogService;
    private final UploadService uploadService;
    private final PhotoUrls photoUrls;
    private final Clock clock;

    /**
     * Returns one page of a household's task board, narrowed and ordered by the request.
     *
     * @param groupUid the household's public UID
     * @param query    what the caller asked for
     * @return the matching page, with the totals the caller needs to render page controls
     * @throws ResourceNotFoundException if no active group has that UID
     * @throws InvalidRequestException   if the filters contradict each other
     */
    public TaskBoardPage getBoard(String groupUid, TaskBoardFilterRequest query) {
        Group group = activeGroup(groupUid);
        Page<Task> page = taskRepository.findAll(
                taskBoardFilter.narrow(group.getIdGroup(), query), taskBoardFilter.pageFor(query));

        LocalDateTime now = LocalDateTime.now(clock);
        Map<Long, List<Tag>> tags = tagsFor(page.getContent());
        // One lookup for the whole page: a board of a hundred chores signs its pictures in one
        // query rather than sending the client back for each.
        Map<String, String> photos = photoUrls.signedUrls(
                page.getContent().stream().map(Task::getPhotoUid).toList(), group.getIdGroup());
        return TaskBoardPage.builder()
                .items(page.getContent().stream()
                        .map(task -> TaskResponse.from(
                                task, tags.getOrDefault(task.getIdTask(), List.of()), now,
                                photos.get(task.getPhotoUid())))
                        .toList())
                .page(page.getNumber())
                .size(page.getSize())
                .totalPages(page.getTotalPages())
                .totalTasks(page.getTotalElements())
                .build();
    }

    /**
     * Lists a household's chores by name - the live ones and the deleted ones alike, narrowed by a
     * search and capped. It feeds the picker that filters the household's activity trail, where a
     * chore that has since been deleted still has entries pointing at it.
     *
     * @param groupUid the household's public UID
     * @param query    the text to match, if any
     * @return the matching chores by name, at most {@link TaskNameQueryRequest#MAX_RESULTS} of them
     * @throws ResourceNotFoundException if no active group has that UID
     */
    // Not the board, and deliberately: a board is live chores with everything a card renders,
    // while this is a name list that has to reach what was deleted.
    public List<TaskNameResponse> getTaskNames(String groupUid, TaskNameQueryRequest query) {
        String search = query.getQ() == null ? "" : query.getQ().trim();
        return taskRepository.searchNames(activeGroup(groupUid).getIdGroup(), search,
                        Limit.of(TaskNameQueryRequest.MAX_RESULTS)).stream()
                .map(TaskNameResponse::from)
                .toList();
    }

    /**
     * Returns a task by its public UID.
     *
     * @param uid the task's public UID
     * @return the task
     * @throws ResourceNotFoundException if no active task has that UID
     */
    public TaskResponse getTaskByUid(String uid) {
        Task task = taskRepository.findDetailedByUidAndIsActiveTrue(uid)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.TASK_NOT_FOUND));
        return TaskResponse.from(task, tagsOf(task), LocalDateTime.now(clock), photoUrlFor(task));
    }

    /**
     * Creates a task in a household, authored by the caller.
     *
     * @param request      the task's details and the household it belongs to
     * @param callerUserId the id of the authenticated caller, recorded as the author
     * @return the created task
     * @throws ResourceNotFoundException if the group, the assignee or the category is not part of
     *                                   the caller's household
     * @throws InvalidRequestException   if the due date has already gone by, a recurring task
     *                                   arrives without one, or it declares a recurrence that
     *                                   cannot be scheduled
     */
    @Transactional
    public TaskResponse createTask(TaskCreateRequest request, Long callerUserId) {
        Group group = activeGroup(request.getGroupUid());
        // Authorship comes from the token: the request has no say in who it is attributed to.
        GroupMember author = groupMemberRepository
                .findByUserIdUserAndGroupIdGroup(callerUserId, group.getIdGroup())
                .filter(member -> Boolean.TRUE.equals(member.getIsActive()))
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.GROUP_MEMBER_NOT_FOUND));

        dueDateRule.requireNotPast(request.getNextDueDate(), group);
        LocalDateTime nextDueDate = utc(request.getNextDueDate());
        requireDueDateForRecurrence(request.getRecurrenceType(), nextDueDate);
        List<Tag> tags = tagResolver.resolve(group, request.getTagNames());
        GroupMember assignee = assigneeIn(group, request.getAssignedToUid());
        GroupMember owner = ownerIn(group, request.getDefaultAssigneeUid());

        Task task = Task.builder()
                .uid(UUID.randomUUID().toString())
                .name(request.getName())
                .description(request.getDescription())
                .priority(request.getPriority())
                .recurrenceType(request.getRecurrenceType())
                // Derived, never sent: a pattern a caller chose could contradict the due date.
                .recurrencePattern(anchorFor(request.getRecurrenceType(), nextDueDate, group))
                .nextDueDate(nextDueDate)
                .requiresPhotoProof(Boolean.TRUE.equals(request.getRequiresPhotoProof()))
                .estimatedTimeMinutes(request.getEstimatedTimeMinutes())
                .status(TaskStatus.TODO)
                .isActive(true)
                .group(group)
                .createdBy(author)
                .assignedTo(firstRoundFor(assignee, owner))
                .defaultAssignee(owner)
                .category(categoryIn(group, request.getCategoryUid()))
                .build();

        // Before the insert: the attach needs the household the photo was signed against and the
        // photo the task currently has, neither of which waits on an id.
        task.setPhotoUid(uploadService.attachTaskPhoto(request.getPhotoUid(), task, callerUserId));

        Task saved = taskRepository.save(task);
        syncTags(saved, List.of(), tags);
        log.info("Task created: uid={} groupUid={}", saved.getUid(), group.getUid());
        // A task created already belonging to somebody is as much an assignment as handing one
        // over later. Creating one for yourself tells you nothing, the actor being dropped.
        if (saved.getAssignedTo() != null) {
            taskNotifications.assigned(saved, author, saved.getAssignedTo());
        }
        auditLogService.recordEvent(AuditEntityType.TASK, saved.getIdTask(), AuditAction.CREATE,
                auditMessage(saved.getName(), "created"), group);
        return TaskResponse.from(saved, tags, LocalDateTime.now(clock), photoUrlFor(saved));
    }

    /**
     * Updates a task's details. Its household and its author are not editable, and neither is its
     * status - with one exception: a finished chore given a recurrence is reopened, because the
     * cadence is a statement that it comes round again.
     *
     * @param uid          the task's public UID
     * @param request      the new details
     * @param callerUserId the id of the authenticated caller, who must own any photo they attach
     * @return the updated task
     * @throws ResourceNotFoundException if no active task has that UID, or the assignee or category
     *                                   is not part of its household
     * @throws InvalidRequestException   if the due date is moved into the past, a recurring task
     *                                   arrives without one, it declares a recurrence that cannot
     *                                   be scheduled, or it names a photo that is not this
     *                                   caller's pending upload for its household
     */
    @Transactional
    public TaskResponse updateTask(String uid, TaskUpdateRequest request, Long callerUserId) {
        Task task = taskRepository.findByUidAndIsActiveTrue(uid)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.TASK_NOT_FOUND));
        Group group = task.getGroup();

        // Against the date the chore already has, not against today alone: an overdue chore must
        // stay editable, and a missed round keeps its anchor parked in the past by design.
        dueDateRule.requireNotMovedIntoPast(request.getNextDueDate(), task.getNextDueDate(), group);
        LocalDateTime nextDueDate = utc(request.getNextDueDate());
        requireDueDateForRecurrence(request.getRecurrenceType(), nextDueDate);

        GroupMember caller = callersMembership(task, callerUserId);
        // Read before the tracked sets below apply anything, so it is still who had the task.
        GroupMember previousHolder = task.getAssignedTo();

        // Both resolved before the tracked sets below, so a reference into another household is
        // refused before any of this task's own fields have moved.
        GroupMember assignee = assigneeIn(group, request.getAssignedToUid());
        GroupMember owner = ownerIn(group, request.getDefaultAssigneeUid());
        Category category = categoryIn(group, request.getCategoryUid());

        // Naming an owner fills an open round, but only as the owner arrives. Doing it on every
        // save would make "John owns this, yet this round is open" impossible to ask for.
        boolean ownerArrived = task.getDefaultAssignee() == null && owner != null;
        GroupMember holder = ownerArrived && assignee == null ? owner : assignee;

        // A finished chore given a cadence comes back: the point of making it repeat is that it
        // comes round again, and no other path would ever reopen it.
        boolean reopens = task.getStatus() == TaskStatus.COMPLETED
                && request.getRecurrenceType() != null;

        // Resolved before the task's own tags are read, because resolving may revive a deleted
        // tag that is already on this task - read first, its join row would look missing and be
        // inserted a second time.
        List<Tag> tags = tagResolver.resolve(group, request.getTagNames());
        List<Tag> current = tagsOf(task);

        AuditChanges changes = AuditChanges.create()
                .set("name", task::getName, task::setName, request.getName())
                .set("description", task::getDescription, task::setDescription, request.getDescription())
                // Values kept from here down: each is a fixed token, a flag, a number or a date, so
                // keeping it discloses nothing a reader cannot already see on the task itself.
                .setVisible("priority", task::getPriority, task::setPriority, request.getPriority())
                .setVisible("recurrenceType", task::getRecurrenceType, task::setRecurrenceType,
                        request.getRecurrenceType())
                .setVisible("nextDueDate", task::getNextDueDate, task::setNextDueDate, nextDueDate)
                .setVisible("requiresPhotoProof", task::getRequiresPhotoProof, task::setRequiresPhotoProof,
                        Boolean.TRUE.equals(request.getRequiresPhotoProof()))
                .setVisible("estimatedTimeMinutes", task::getEstimatedTimeMinutes,
                        task::setEstimatedTimeMinutes, request.getEstimatedTimeMinutes())
                // Compared by id: two loads of one row are not the same object, so comparing the
                // entities would call every reassignment a change.
                .track(ASSIGNED_TO_UID, idOf(task.getAssignedTo()), idOf(holder))
                .track("defaultAssigneeUid", idOf(task.getDefaultAssignee()), idOf(owner))
                .track("categoryUid", idOf(task.getCategory()), idOf(category))
                // Names only: a tag is text a member wrote, and a group's trail is kept for
                // good and read by every one of them.
                .track("tagNames", tagIds(current), tagIds(tags))
                // Names only, like a group's and an account's: the uid is a pointer, and what it
                // points at says nothing a trail reader can use.
                .set("photoUid", task::getPhotoUid, task::setPhotoUid,
                        uploadService.attachTaskPhoto(request.getPhotoUid(), task, callerUserId));

        if (reopens) {
            // Recorded, not silent: a trail reader has to be able to see why a chore that was done
            // is waiting again.
            changes.setVisible("status", task::getStatus, task::setStatus, TaskStatus.TODO);
            // The timestamp belongs to the round that was done, and TaskResponse publishes it - so
            // a reopened chore would otherwise still read as done on the card.
            task.setDateCompleted(null);
        }

        task.setAssignedTo(holder);
        task.setDefaultAssignee(owner);
        task.setCategory(category);

        // Re-derived rather than tracked: the anchor is a restatement of the due date, so an entry
        // naming it would say the same thing twice.
        task.setRecurrencePattern(
                anchorFor(task.getRecurrenceType(), task.getNextDueDate(), task.getGroup()));

        Task saved = taskRepository.save(task);
        syncTags(saved, current, tags);

        auditLogService.recordEvent(AuditEntityType.TASK, saved.getIdTask(), AuditAction.UPDATE,
                auditMessage(saved.getName(), "updated"), group, changes);

        // A PUT carries the whole task, so the holder arrives unchanged on most edits: raising on
        // every save would tell somebody their task was assigned to them each time its description
        // was fixed. Compared by id, two loads of one row not being the same object.
        if (!Objects.equals(idOf(previousHolder), idOf(holder))) {
            if (previousHolder != null) {
                taskNotifications.unassigned(saved, caller, previousHolder);
            }
            if (holder != null) {
                taskNotifications.assigned(saved, caller, holder);
            }
        }
        taskNotifications.updated(saved, caller, changes.fields());

        return TaskResponse.from(saved, tags, LocalDateTime.now(clock), photoUrlFor(saved));
    }

    /**
     * Takes an unassigned chore. Its own endpoint rather than a plain assignment, because taking
     * one needs no right over the task beyond membership - whereas handing a chore to somebody
     * else does.
     *
     * @param uid          the task's public UID
     * @param callerUserId the acting user, from the JWT
     * @return the task, now the caller's
     * @throws ResourceNotFoundException if no active task has that UID
     * @throws AccessDeniedException     if the caller is not an active member of the household
     * @throws BusinessRuleException     if somebody already has the chore
     */
    @Transactional
    public TaskResponse claimTask(String uid, Long callerUserId) {
        Task task = taskRepository.findForUpdateByUid(uid)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.TASK_NOT_FOUND));
        GroupMember caller = callersMembership(task, callerUserId);
        if (task.getAssignedTo() != null) {
            // Taken, whether by the caller or by anybody else. Handing a chore on is a different
            // act with a different right behind it, so claiming must not quietly do it.
            throw new BusinessRuleException("Somebody already has this chore",
                    ErrorCodes.TASK_ALREADY_ASSIGNED);
        }

        AuditChanges changes = AuditChanges.create()
                .track(ASSIGNED_TO_UID, null, caller.getIdGroupMember());
        task.setAssignedTo(caller);
        Task saved = taskRepository.save(task);

        log.info("Task claimed: uid={}", uid);
        auditLogService.recordEvent(AuditEntityType.TASK, saved.getIdTask(), AuditAction.TASK_CLAIMED,
                auditMessage(saved.getName(), "claimed"), saved.getGroup(), changes);
        taskNotifications.claimed(saved, caller);
        return TaskResponse.from(saved, tagsOf(saved), LocalDateTime.now(clock), photoUrlFor(saved));
    }

    /**
     * Hands a chore to a member of its household, or releases it back to the pool when no member is
     * named. Gated on the right to change the task rather than on membership: deciding who does a
     * chore is not the same as doing it.
     *
     * @param uid          the task's public UID
     * @param request      who to assign it to, or nothing to release it
     * @param callerUserId the caller, named as the actor on the notification
     * @return the task, with its new assignee
     * @throws ResourceNotFoundException if no active task has that UID, or the member named is not
     *                                   an active member of its household
     */
    @Transactional
    public TaskResponse assignTask(String uid, AssignTaskRequest request, Long callerUserId) {
        Task task = taskRepository.findByUidAndIsActiveTrue(uid)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.TASK_NOT_FOUND));
        GroupMember assignee = assigneeIn(task.getGroup(), request.getMemberUid());
        GroupMember caller = callersMembership(task, callerUserId);
        GroupMember previousHolder = task.getAssignedTo();

        AuditChanges changes = AuditChanges.create()
                .track(ASSIGNED_TO_UID, idOf(task.getAssignedTo()), idOf(assignee));
        task.setAssignedTo(assignee);
        Task saved = taskRepository.save(task);

        log.info("Task assignee set: uid={} assigned={}", uid, assignee != null);
        auditLogService.recordEvent(AuditEntityType.TASK, saved.getIdTask(), AuditAction.TASK_ASSIGNED,
                auditMessage(saved.getName(), assignee != null ? "assigned" : "released"),
                saved.getGroup(), changes);

        // Both halves are news, to different people: the new holder is told it is theirs, and
        // whoever had it is told it is not. A release names nobody, so it is only the latter.
        if (previousHolder != null && !previousHolder.equals(assignee)) {
            taskNotifications.unassigned(saved, caller, previousHolder);
        }
        if (assignee != null) {
            taskNotifications.assigned(saved, caller, assignee);
        }
        return TaskResponse.from(saved, tagsOf(saved), LocalDateTime.now(clock), photoUrlFor(saved));
    }

    /**
     * Nudges whoever holds a task, so they hear that somebody is waiting on it. Any member
     * may: asking is not a right over the task. It changes nothing, so nothing is returned -
     * the read is transactional only because naming the actor walks to their account.
     *
     * @param uid          the task's public UID
     * @param callerUserId the acting user, named as the actor on the notification
     * @throws ResourceNotFoundException if no active task has that UID
     * @throws AccessDeniedException     if the caller is not an active member of the group
     * @throws BusinessRuleException     if nobody holds the task, it is no longer waiting, or
     *                                   the caller holds it themselves
     */
    @Transactional(readOnly = true)
    public void nudge(String uid, Long callerUserId) {
        Task task = taskRepository.findDetailedByUidAndIsActiveTrue(uid)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.TASK_NOT_FOUND));
        GroupMember caller = callersMembership(task, callerUserId);
        GroupMember assignee = task.getAssignedTo();
        if (assignee == null) {
            // A nudge says the task is yours and it is waiting, so it needs somebody it is
            // actually waiting on. The fix is to assign it, which the code says.
            throw new BusinessRuleException("Nobody has this task yet",
                    ErrorCodes.TASK_NOT_ASSIGNED);
        }
        if (!TaskStatus.OPEN.contains(task.getStatus())) {
            throw new BusinessRuleException("This task is not waiting to be done",
                    ErrorCodes.TASK_NOT_OPEN);
        }
        if (Objects.equals(assignee.getIdGroupMember(), caller.getIdGroupMember())) {
            throw new BusinessRuleException("You already have this task",
                    ErrorCodes.TASK_NUDGE_SELF);
        }

        log.info("Task nudged: uid={}", uid);
        taskNotifications.nudged(task, caller, assignee);
    }

    /**
     * Retires a task the household has stopped doing. It leaves every board but keeps its history,
     * which is what separates this from deleting it.
     *
     * @param uid          the task's public UID
     * @param callerUserId the acting user, named as the actor on the notification
     * @return the archived task
     * @throws ResourceNotFoundException if no active task has that UID
     * @throws AccessDeniedException     if the caller is not an active member of the household
     */
    @Transactional
    public TaskResponse archiveTask(String uid, Long callerUserId) {
        Task task = taskRepository.findByUidAndIsActiveTrue(uid)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.TASK_NOT_FOUND));
        GroupMember caller = callersMembership(task, callerUserId);
        AuditChanges changes = AuditChanges.create()
                .setVisible("status", task::getStatus, task::setStatus, TaskStatus.ARCHIVED);
        Task saved = taskRepository.save(task);
        log.info("Task archived: uid={}", uid);
        auditLogService.recordEvent(AuditEntityType.TASK, saved.getIdTask(), AuditAction.TASK_ARCHIVED,
                auditMessage(saved.getName(), "archived"), saved.getGroup(), changes);
        taskNotifications.archived(saved, caller);
        return TaskResponse.from(saved, tagsOf(saved), LocalDateTime.now(clock), photoUrlFor(saved));
    }

    /**
     * Soft-deletes a task.
     *
     * @param uid          the task's public UID
     * @param callerUserId the acting user, named as the actor on the notification
     * @throws ResourceNotFoundException if no active task has that UID
     * @throws AccessDeniedException     if the caller is not an active member of the household
     */
    @Transactional
    public void deleteTask(String uid, Long callerUserId) {
        // Filtered, so deleting twice is a 404 rather than a second entry on the task's trail.
        Task task = taskRepository.findByUidAndIsActiveTrue(uid)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.TASK_NOT_FOUND));
        GroupMember caller = callersMembership(task, callerUserId);
        // Raised before the row goes, so the snapshot still reads its name and the stake set is
        // still resolvable from its memberships.
        taskNotifications.deleted(task, caller);
        task.setIsActive(false);
        // Nothing reads a deleted task's photo again, so release it rather than leave the object
        // paid for and unreachable.
        uploadService.releaseTaskPhoto(task);
        taskRepository.save(task);
        log.info("Task soft-deleted: uid={}", uid);
        auditLogService.recordEvent(AuditEntityType.TASK, task.getIdTask(), AuditAction.DELETE,
                auditMessage(task.getName(), "deleted"), task.getGroup());
    }

    // A recurring task without a due date has no schedule to recur on, and nothing later would
    // give it one.
    private void requireDueDateForRecurrence(RecurrenceType type, LocalDateTime nextDueDate) {
        if (type != null && nextDueDate == null) {
            throw new InvalidRequestException("A recurring task needs a due date to recur from");
        }
    }

    /**
     * Brings a task's join rows in line with the tags it should carry, writing only the
     * difference. Reinserting every row on each save would reset {@code date_created} on rows
     * nothing touched, which is the only record of when a task was tagged.
     *
     * <p>Rows pointing at a <em>deleted</em> tag are not in {@code current} and so are left
     * alone. The caller cannot see those labels, so an edit of theirs is no reason to drop
     * them - and dropping them would stop reviving the tag from bringing it back here.
     */
    private void syncTags(Task task, List<Tag> current, List<Tag> wanted) {
        Set<Long> currentIds = ids(current);
        Set<Long> wantedIds = ids(wanted);
        // Hard-deleted, unlike everything else here: a join row holds no state of its own, so
        // there is nothing left to keep once the label comes off the task.
        current.stream()
                .filter(tag -> !wantedIds.contains(tag.getIdTag()))
                .forEach(tag -> taskTagRepository
                        .deleteByTaskIdTaskAndTagIdTag(task.getIdTask(), tag.getIdTag()));
        wanted.stream()
                .filter(tag -> !currentIds.contains(tag.getIdTag()))
                .forEach(tag -> taskTagRepository
                        .save(TaskTag.builder().task(task).tag(tag).build()));
    }

    // The household comes off the chore rather than the request: the read is already authorized
    // for it, and matching it is what keeps a pointer somewhere else from being signed.
    private String photoUrlFor(Task task) {
        return photoUrls.signedUrl(task.getPhotoUid(), task.getGroup().getIdGroup());
    }

    private List<Tag> tagsOf(Task task) {
        return tagRepository.findActiveByTask(task.getIdTask());
    }

    /**
     * The live tags of a whole board page, by task id. One query for the page rather than one
     * per task, which is why a task entity carries no tag collection of its own.
     */
    private Map<Long, List<Tag>> tagsFor(List<Task> tasks) {
        if (tasks.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = tasks.stream().map(Task::getIdTask).toList();
        return taskTagRepository.findActiveByTasks(ids).stream().collect(Collectors.groupingBy(
                link -> link.getTask().getIdTask(),
                Collectors.mapping(TaskTag::getTag, Collectors.toList())));
    }

    private static Set<Long> ids(List<Tag> tags) {
        return tags.stream().map(Tag::getIdTag).collect(Collectors.toSet());
    }

    // Sorted, so the comparison is about which tags the task carries rather than what order
    // they arrived in. The ids never leave this method: track() keeps neither value.
    private static List<Long> tagIds(List<Tag> tags) {
        return tags.stream().map(Tag::getIdTag).sorted().toList();
    }

    private Map<String, Object> anchorFor(RecurrenceType type, LocalDateTime nextDueDate,
                                          Group group) {
        return type == null ? null : recurrenceSchedule.anchorFor(type, nextDueDate, group);
    }

    /**
     * The membership named by the caller, or null when nobody was named — an unassigned task sits
     * in the household's pool for anybody to claim.
     *
     * <p>A membership of another household answers "not found" rather than "not allowed": a 403
     * would confirm the uid belongs to somebody, somewhere.
     */
    // The caller as a member of this task's household. Resolved here rather than trusted from
    // the expression layer, which answers only whether they may call at all.
    private GroupMember callersMembership(Task task, Long callerUserId) {
        if (callerUserId == null) {
            throw new AccessDeniedException(ErrorMessages.ACCESS_DENIED);
        }
        return groupMemberRepository
                .findByUserIdUserAndGroupIdGroup(callerUserId, task.getGroup().getIdGroup())
                .filter(member -> Boolean.TRUE.equals(member.getIsActive()))
                .orElseThrow(() -> new AccessDeniedException(ErrorMessages.ACCESS_DENIED));
    }

    // An owner named on a chore nobody holds takes the first round too, so naming one does not
    // read as having changed nothing.
    private GroupMember firstRoundFor(GroupMember assignee, GroupMember owner) {
        return assignee != null ? assignee : owner;
    }

    private GroupMember assigneeIn(Group group, String memberUid) {
        return memberIn(group, memberUid, ErrorMessages.ASSIGNED_MEMBER_NOT_FOUND);
    }

    private Group activeGroup(String groupUid) {
        return groupRepository.findByUidAndIsActiveTrue(groupUid)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.GROUP_NOT_FOUND));
    }

    // Its own message rather than the assignee's: a form sends both pickers, so one shared
    // "not found" cannot say which of them the caller got wrong.
    private GroupMember ownerIn(Group group, String memberUid) {
        return memberIn(group, memberUid, ErrorMessages.DEFAULT_ASSIGNEE_NOT_FOUND);
    }

    private GroupMember memberIn(Group group, String memberUid, String notFound) {
        if (memberUid == null) {
            return null;
        }
        return groupMemberRepository.findByUid(memberUid)
                .filter(member -> Boolean.TRUE.equals(member.getIsActive()))
                .filter(member -> member.getGroup().getIdGroup().equals(group.getIdGroup()))
                .orElseThrow(() -> new ResourceNotFoundException(notFound));
    }

    // Categories are scoped to a household too, so one from another household is as absent as one
    // that never existed.
    private Category categoryIn(Group group, String categoryUid) {
        if (categoryUid == null) {
            return null;
        }
        return categoryRepository.findByUidAndIsActiveTrue(categoryUid)
                .filter(category -> category.getGroup().getIdGroup().equals(group.getIdGroup()))
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.CATEGORY_NOT_FOUND));
    }

    // The column holds UTC with no zone of its own, so the caller's offset is applied here rather
    // than compared against it - the request states an instant, the column stores one.
    private LocalDateTime utc(OffsetDateTime value) {
        return value != null ? value.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime() : null;
    }

    private static String auditMessage(String name, String verb) {
        return "Task \"" + name + "\" " + verb;
    }

    // An id off a lazy association is served by the proxy, so neither of these loads the row.
    private static Long idOf(GroupMember member) {
        return member != null ? member.getIdGroupMember() : null;
    }

    private static Long idOf(Category category) {
        return category != null ? category.getIdCategory() : null;
    }
}
