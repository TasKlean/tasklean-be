package com.tasklean.api.domain.task;

import com.tasklean.api.common.ErrorCodes;
import com.tasklean.api.common.ErrorMessages;
import com.tasklean.api.common.exception.InvalidRequestException;
import com.tasklean.api.common.exception.BusinessRuleException;
import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.domain.auditlog.AuditAction;
import com.tasklean.api.domain.auditlog.AuditChanges;
import com.tasklean.api.domain.auditlog.AuditEntityType;
import com.tasklean.api.domain.auditlog.AuditFieldChange;
import com.tasklean.api.domain.auditlog.AuditLogService;
import com.tasklean.api.domain.category.Category;
import com.tasklean.api.domain.category.CategoryRepository;
import com.tasklean.api.domain.group.GroupClock;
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
import com.tasklean.api.domain.task.dto.TaskResponse;
import com.tasklean.api.domain.task.dto.TaskCreateRequest;
import com.tasklean.api.domain.task.dto.TaskNameQueryRequest;
import com.tasklean.api.domain.task.dto.TaskNameResponse;
import com.tasklean.api.domain.task.dto.TaskUpdateRequest;
import com.tasklean.api.domain.upload.PhotoUrls;
import com.tasklean.api.domain.upload.UploadService;
import com.tasklean.api.domain.user.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TaskServiceTest {

    @Mock
    private TaskRepository taskRepository;
    @Mock
    private GroupRepository groupRepository;
    @Mock
    private GroupMemberRepository groupMemberRepository;
    @Mock
    private CategoryRepository categoryRepository;
    @Mock
    private TagRepository tagRepository;
    @Mock
    private TaskTagRepository taskTagRepository;
    @Mock
    private TagResolver tagResolver;
    @Mock
    private TaskBoardFilter taskBoardFilter;
    // The real one: the anchor it derives is part of what these tests are checking.
    @Spy
    private RecurrenceSchedule recurrenceSchedule = new RecurrenceSchedule();
    // Real too, so a refused due date is proven at the service rather than at a mock.
    @Spy
    private DueDateRule dueDateRule = new DueDateRule(new GroupClock(Clock.systemUTC()));
    @Mock
    private TaskNotifications taskNotifications;
    @Mock
    private AuditLogService auditLogService;
    @Mock
    private UploadService uploadService;

    @Mock
    private PhotoUrls photoUrls;
    @Spy
    private Clock clock = Clock.systemUTC();
    // The service reads the group's calendar rather than the server's, so this is what it
    // asks for the time now.
    @Spy
    private GroupClock groupClock = new GroupClock(Clock.systemUTC());
    @InjectMocks
    private TaskService taskService;

    private static final Long GROUP_ID = 10L;
    private static final Long CALLER_USER_ID = 99L;
    private static final Long AUTHOR_ID = 5L;

    private Group group() {
        return Group.builder().idGroup(GROUP_ID).uid("grp-1").isActive(true).timeZone("UTC").build();
    }

    private GroupMember member(Long id) {
        return member(id, group());
    }

    private GroupMember member(Long id, Group group) {
        return GroupMember.builder().idGroupMember(id).uid("gm-" + id).isActive(true).group(group)
                .user(User.builder().idUser(id).uid("usr-" + id).name("Member").build()).build();
    }

    private Task task() {
        return Task.builder().idTask(1L).uid("tsk-1").name("Clean").priority(TaskPriority.LOW)
                .status(TaskStatus.TODO).requiresPhotoProof(false).isActive(true)
                .group(group()).createdBy(member(AUTHOR_ID)).build();
    }

    private Tag tag(Long id, String name) {
        return Tag.builder().idTag(id).name(name).isActive(true).group(group()).build();
    }

    private void resolvesTo(Tag... tags) {
        when(tagResolver.resolve(any(), any())).thenReturn(List.of(tags));
    }

    private void taskAlreadyCarries(Tag... tags) {
        when(tagRepository.findActiveByTask(1L)).thenReturn(List.of(tags));
    }

    private TaskTag savedLink() {
        ArgumentCaptor<TaskTag> saved = ArgumentCaptor.forClass(TaskTag.class);
        verify(taskTagRepository).save(saved.capture());
        return saved.getValue();
    }

    private TaskCreateRequest createRequest() {
        TaskCreateRequest r = new TaskCreateRequest();
        r.setGroupUid("grp-1");
        r.setName("Clean");
        r.setPriority(TaskPriority.MEDIUM);
        return r;
    }

    private TaskUpdateRequest updateRequest() {
        TaskUpdateRequest r = new TaskUpdateRequest();
        r.setName("Clean");
        r.setPriority(TaskPriority.LOW);
        return r;
    }

    // The caller as a member of the task's household, for a path that names them as the actor.
    // Lenient and class-wide: every write path resolves the caller now, so being a member is a
    // precondition of reaching any of them rather than a fact one test at a time sets up.
    @BeforeEach
    void callerIsAMemberOfTheHousehold() {
        lenient().when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(CALLER_USER_ID, GROUP_ID))
                .thenReturn(Optional.of(member(AUTHOR_ID)));
    }

    private void callerIsAMember(Task task) {
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(CALLER_USER_ID,
                task.getGroup().getIdGroup())).thenReturn(Optional.of(member(AUTHOR_ID)));
    }

    private void callerIsAMember() {
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.of(group()));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(CALLER_USER_ID, GROUP_ID))
                .thenReturn(Optional.of(member(AUTHOR_ID)));
    }

    private void savesWhatItIsGiven() {
        when(taskRepository.save(any(Task.class))).thenAnswer(i -> i.getArgument(0));
    }

    private Task savedTask() {
        ArgumentCaptor<Task> saved = ArgumentCaptor.forClass(Task.class);
        verify(taskRepository).save(saved.capture());
        return saved.getValue();
    }

    private AuditChanges capturedChanges() {
        return capturedChanges(AuditAction.UPDATE);
    }

    private AuditChanges capturedChanges(AuditAction action) {
        ArgumentCaptor<AuditChanges> changes = ArgumentCaptor.forClass(AuditChanges.class);
        verify(auditLogService).recordEvent(eq(AuditEntityType.TASK), eq(1L), eq(action),
                any(), any(), changes.capture());
        return changes.getValue();
    }

    private TaskBoardPage board(Task... tasks) {
        when(taskRepository.findAll(ArgumentMatchers.<Specification<Task>>any(), any(PageRequest.class)))
                .thenReturn(new PageImpl<>(List.of(tasks), PageRequest.of(0, 20), tasks.length));
        when(taskBoardFilter.pageFor(any())).thenReturn(PageRequest.of(0, 20));
        return taskService.getBoard("grp-1", new TaskBoardFilterRequest());
    }

    private void householdExists() {
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.of(group()));
    }

    @Test
    void getBoard_matchingTasks_carriesThePageTotals() {
        householdExists();

        TaskBoardPage page = board(task());

        // The totals are the whole point of page numbers: without them a client cannot render
        // a pager at all.
        assertThat(page.getItems()).hasSize(1);
        assertThat(page.getPage()).isZero();
        assertThat(page.getSize()).isEqualTo(20);
        assertThat(page.getTotalPages()).isEqualTo(1);
        assertThat(page.getTotalTasks()).isEqualTo(1);
    }

    @Test
    void getBoard_aPageOfTasks_signsEveryPictureInOneLookup() {
        householdExists();
        Task withPhoto = task();
        withPhoto.setPhotoUid("upl-1");
        Task second = task();
        second.setIdTask(2L);
        second.setPhotoUid("upl-2");
        when(photoUrls.signedUrls(List.of("upl-1", "upl-2"), 10L))
                .thenReturn(Map.of("upl-1", "https://one", "upl-2", "https://two"));

        TaskBoardPage page = board(withPhoto, second);

        // One lookup for the page, and the URL rides on the answer so the client needs no
        // second call per picture.
        assertThat(page.getItems()).extracting(TaskResponse::getPhotoSignedUrl)
                .containsExactly("https://one", "https://two");
    }

    @Test
    void getBoard_aChoreWithNoPicture_carriesNoSignedUrl() {
        householdExists();

        TaskBoardPage page = board(task());

        assertThat(page.getItems().getFirst().getPhotoSignedUrl()).isNull();
    }

    @Test
    void getBoard_aPageOfTasks_loadsEveryTagInOneQuery() {
        householdExists();
        Task second = task();
        second.setIdTask(2L);
        when(taskTagRepository.findActiveByTasks(List.of(1L, 2L))).thenReturn(List.of());

        board(task(), second);

        // One query for the page rather than one per task, which is why a task carries no tag
        // collection of its own.
        verify(taskTagRepository).findActiveByTasks(List.of(1L, 2L));
        verify(tagRepository, never()).findActiveByTask(any());
    }

    @Test
    void getBoard_emptyPage_asksForNoTagsAtAll() {
        householdExists();

        assertThat(board().getItems()).isEmpty();
        verifyNoInteractions(taskTagRepository);
    }

    @Test
    void getBoard_pastDueAndStillOpen_readsAsOverdue() {
        householdExists();
        Task late = task();
        late.setDueDate(LocalDate.now(ZoneOffset.UTC).minusDays(1));

        assertThat(board(late).getItems().getFirst().getOverdue()).isTrue();
    }

    @Test
    void getBoard_pastDueButAlreadyDone_doesNotReadAsOverdue() {
        householdExists();
        Task done = task();
        done.setDueDate(LocalDate.now(ZoneOffset.UTC).minusDays(1));
        done.setStatus(TaskStatus.COMPLETED);

        // A chore completed late is history, not an outstanding job.
        assertThat(board(done).getItems().getFirst().getOverdue()).isFalse();
    }

    @Test
    void getBoard_undatedTask_doesNotReadAsOverdue() {
        householdExists();

        assertThat(board(task()).getItems().getFirst().getOverdue()).isFalse();
    }

    // --- the chore-name list behind the activity trail's picker ---

    @Test
    void getTaskNames_matching_namesLiveAndDeletedChoresAlike() {
        householdExists();
        when(taskRepository.searchNames(eq(GROUP_ID), eq("dis"), any())).thenReturn(List.of(
                task(),
                Task.builder().idTask(2L).uid("tsk-2").name("Dishwasher").isActive(false).build()));

        List<TaskNameResponse> names = taskService.getTaskNames("grp-1", nameQuery("dis"));

        // A deleted chore still has a trail pointing at it, so the picker that filters that trail
        // has to be able to name it - which the board deliberately cannot.
        assertThat(names).extracting(TaskNameResponse::getName)
                .containsExactly("Clean", "Dishwasher");
        assertThat(names).extracting(TaskNameResponse::getIsActive)
                .containsExactly(true, false);
    }

    @Test
    void getTaskNames_always_capsWhatOneCallAnswersWith() {
        householdExists();

        taskService.getTaskNames("grp-1", nameQuery("a"));

        // Capped rather than paged: a picker is typed into, so narrowing the search is what
        // reaches a name the cap left out.
        verify(taskRepository).searchNames(GROUP_ID, "a",
                Limit.of(TaskNameQueryRequest.MAX_RESULTS));
    }

    @Test
    void getTaskNames_noSearch_asksForTheWholeList() {
        householdExists();

        taskService.getTaskNames("grp-1", nameQuery(null));

        // An absent search becomes an empty string, which the LIKE treats as "everything" - one
        // query for both cases rather than a branch, as the tag list does.
        verify(taskRepository).searchNames(eq(GROUP_ID), eq(""), any());
    }

    @Test
    void getTaskNames_deletedHousehold_isNotFound() {
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskService.getTaskNames("grp-1", nameQuery(null)))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(taskRepository, never()).searchNames(any(), any(), any());
    }

    private TaskNameQueryRequest nameQuery(String q) {
        TaskNameQueryRequest query = new TaskNameQueryRequest();
        query.setQ(q);
        return query;
    }

    @Test
    void getBoard_deletedHousehold_isNotFound() {
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskService.getBoard("grp-1", new TaskBoardFilterRequest()))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(taskRepository, never())
                .findAll(ArgumentMatchers.<Specification<Task>>any(), any(PageRequest.class));
    }

    @Test
    void getTaskByUid_found_returnsIt() {
        when(taskRepository.findDetailedByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task()));

        assertThat(taskService.getTaskByUid("tsk-1").getUid()).isEqualTo("tsk-1");
    }

    @Test
    void getTaskByUid_always_namesPeopleByMembershipAndNotByAccount() {
        Task task = task();
        task.setAssignedTo(member(7L));
        when(taskRepository.findDetailedByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task));

        TaskResponse response = taskService.getTaskByUid("tsk-1");

        // The membership uid is what every group-scoped write takes - the assignee field, the
        // assignee PUT, the board's filter - so a client can send back what it just read. The
        // account uid would round-trip into none of them, and a member cannot even read it.
        assertThat(response.getAssignedTo().getMemberUid()).isEqualTo("gm-7");
        assertThat(response.getCreatedBy().getMemberUid()).isEqualTo("gm-" + AUTHOR_ID);
    }

    @Test
    void getTaskByUid_deleted_isNotFound() {
        // The filtered finder is the whole guard: a soft-deleted task stays resolvable for the
        // authorization layer, so only this lookup keeps it out of a response.
        when(taskRepository.findDetailedByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskService.getTaskByUid("tsk-1"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createTask_attributesItToTheCallerNotTheRequest() {
        callerIsAMember();
        savesWhatItIsGiven();

        taskService.createTask(createRequest(), CALLER_USER_ID);

        assertThat(savedTask().getCreatedBy().getIdGroupMember()).isEqualTo(AUTHOR_ID);
    }

    @Test
    void createTask_startsItWaitingToBeDone() {
        callerIsAMember();
        savesWhatItIsGiven();

        taskService.createTask(createRequest(), CALLER_USER_ID);

        assertThat(savedTask().getStatus()).isEqualTo(TaskStatus.TODO);
    }

    @Test
    void createTask_callerIsNotAMemberOfTheHousehold_isNotFound() {
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.of(group()));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(CALLER_USER_ID, GROUP_ID))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskService.createTask(createRequest(), CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createTask_deletedHousehold_isNotFound() {
        when(groupRepository.findByUidAndIsActiveTrue("grp-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskService.createTask(createRequest(), CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createTask_monthly_anchorsItToTheFirstDueDay() {
        callerIsAMember();
        savesWhatItIsGiven();
        TaskCreateRequest r = createRequest();
        r.setRecurrenceType(RecurrenceType.MONTHLY);
        // Relative to today: a literal date would start failing the due-date rule the day it
        // slipped into the past.
        LocalDate due = LocalDate.now(ZoneOffset.UTC).plusDays(4);
        r.setDueDate(due);

        taskService.createTask(r, CALLER_USER_ID);

        assertThat(savedTask().getRecurrencePattern())
                .containsExactly(Map.entry("dayOfMonth", due.getDayOfMonth()));
    }

    @Test
    void createTask_daily_storesNoPattern() {
        callerIsAMember();
        savesWhatItIsGiven();
        TaskCreateRequest r = createRequest();
        r.setRecurrenceType(RecurrenceType.DAILY);
        r.setDueDate(LocalDate.now(ZoneOffset.UTC).plusDays(1));

        taskService.createTask(r, CALLER_USER_ID);

        // Nothing to anchor: a daily task recurs on the day after whatever it is due.
        assertThat(savedTask().getRecurrencePattern()).isNull();
    }

    @Test
    void createTask_dueDateAlreadyGoneBy_isRefused() {
        callerIsAMember();
        TaskCreateRequest r = createRequest();
        r.setDueDate(LocalDate.now(ZoneOffset.UTC).minusDays(1));

        assertThatThrownBy(() -> taskService.createTask(r, CALLER_USER_ID))
                .isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("cannot be in the past");

        verify(taskRepository, never()).save(any());
    }

    @Test
    void updateTask_finishedOneOffGivenACadence_comesBackToTodo() {
        Task done = task();
        done.setStatus(TaskStatus.COMPLETED);
        done.setDateCompleted(LocalDateTime.now(ZoneOffset.UTC).minusDays(2));
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(done));
        savesWhatItIsGiven();
        TaskUpdateRequest r = updateRequest();
        r.setRecurrenceType(RecurrenceType.WEEKLY);
        r.setDueDate(LocalDate.now(ZoneOffset.UTC).plusDays(5));

        taskService.updateTask("tsk-1", r, CALLER_USER_ID);

        // Left COMPLETED it would be a repeating chore the board hides, the sweeper skips and the
        // card still calls done - reachable only by filtering for finished chores.
        assertThat(savedTask().getStatus()).isEqualTo(TaskStatus.TODO);
        assertThat(savedTask().getDateCompleted()).isNull();
        assertThat(capturedChanges().entries())
                .contains(new AuditFieldChange("status", "COMPLETED", "TODO"));
    }

    @Test
    void updateTask_finishedOneOffEditedAndStillAOneOff_staysDone() {
        Task done = task();
        done.setStatus(TaskStatus.COMPLETED);
        LocalDateTime finished = LocalDateTime.now(ZoneOffset.UTC).minusDays(2);
        done.setDateCompleted(finished);
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(done));
        savesWhatItIsGiven();
        TaskUpdateRequest r = updateRequest();
        r.setName("Scrub");

        taskService.updateTask("tsk-1", r, CALLER_USER_ID);

        // Only a cadence reopens a chore. Renaming one that is done does not undo it.
        assertThat(savedTask().getStatus()).isEqualTo(TaskStatus.COMPLETED);
        assertThat(savedTask().getDateCompleted()).isEqualTo(finished);
    }

    @Test
    void updateTask_dueDateMovedIntoThePast_isRefused() {
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task()));
        TaskUpdateRequest r = updateRequest();
        r.setDueDate(LocalDate.now(ZoneOffset.UTC).minusDays(1));

        assertThatThrownBy(() -> taskService.updateTask("tsk-1", r, CALLER_USER_ID))
                .isInstanceOf(InvalidRequestException.class);

        verify(taskRepository, never()).save(any());
    }

    @Test
    void updateTask_anOverdueChoreKeepingItsDueDate_isAllowed() {
        Task overdue = task();
        overdue.setDueDate(LocalDate.now(ZoneOffset.UTC).minusDays(3));
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(overdue));
        savesWhatItIsGiven();
        TaskUpdateRequest r = updateRequest();
        r.setName("Scrub");
        r.setDueDate(overdue.getDueDate());

        taskService.updateTask("tsk-1", r, CALLER_USER_ID);

        // A PUT carries the whole task, so refusing every past date would leave an overdue chore
        // unable to be renamed or reassigned without rescheduling it first.
        assertThat(savedTask().getName()).isEqualTo("Scrub");
    }

    @Test
    void createTask_recurringWithoutADueDate_isRefused() {
        callerIsAMember();
        TaskCreateRequest r = createRequest();
        r.setRecurrenceType(RecurrenceType.WEEKLY);

        assertThatThrownBy(() -> taskService.createTask(r, CALLER_USER_ID))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void createTask_oneOffWithoutADueDate_isAllowed() {
        callerIsAMember();
        savesWhatItIsGiven();

        taskService.createTask(createRequest(), CALLER_USER_ID);

        assertThat(savedTask().getDueDate()).isNull();
    }

    @Test
    void createTask_noPriorityAsked_leavesItUnprioritised() {
        callerIsAMember();
        savesWhatItIsGiven();
        TaskCreateRequest r = createRequest();
        r.setPriority(null);

        taskService.createTask(r, CALLER_USER_ID);

        // Not every chore is triaged, and defaulting one to MEDIUM would record a decision
        // nobody made - the board sorts the unset ones last instead.
        assertThat(savedTask().getPriority()).isNull();
    }

    @Test
    void createTask_dueDate_isStoredAsSent() {
        callerIsAMember();
        savesWhatItIsGiven();
        TaskCreateRequest r = createRequest();
        LocalDate day = LocalDate.now(ZoneOffset.UTC).plusDays(2);
        r.setDueDate(day);
        r.setDueTime(LocalTime.of(9, 0));

        taskService.createTask(r, CALLER_USER_ID);

        // The day and time somebody picked, with nothing between them and the stored value: they
        // are written on the group's clock, so there is no offset left to convert.
        assertThat(savedTask().getDueDate()).isEqualTo(day);
        assertThat(savedTask().getDueTime()).isEqualTo(LocalTime.of(9, 0));
    }

    @Test
    void createTask_assigneeFromAnotherHousehold_isNotFound() {
        callerIsAMember();
        // A real membership, from another household. Not found rather than forbidden: a 403 would
        // confirm the uid belongs to someone, somewhere.
        when(groupMemberRepository.findByUid("gm-6"))
                .thenReturn(Optional.of(member(6L, Group.builder().idGroup(77L).build())));
        TaskCreateRequest r = createRequest();
        r.setAssignedToUid("gm-6");

        assertThatThrownBy(() -> taskService.createTask(r, CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createTask_assigneeWhoHasLeft_isNotFound() {
        callerIsAMember();
        GroupMember former = member(6L);
        former.setIsActive(false);
        when(groupMemberRepository.findByUid("gm-6")).thenReturn(Optional.of(former));
        TaskCreateRequest r = createRequest();
        r.setAssignedToUid("gm-6");

        assertThatThrownBy(() -> taskService.createTask(r, CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createTask_categoryFromAnotherHousehold_isNotFound() {
        callerIsAMember();
        when(categoryRepository.findByUidAndIsActiveTrue("cat-3")).thenReturn(Optional.of(Category.builder()
                .uid("cat-3").isActive(true).group(Group.builder().idGroup(77L).build()).build()));
        TaskCreateRequest r = createRequest();
        r.setCategoryUid("cat-3");

        assertThatThrownBy(() -> taskService.createTask(r, CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createTask_noAssignee_leavesItInThePool() {
        callerIsAMember();
        savesWhatItIsGiven();

        taskService.createTask(createRequest(), CALLER_USER_ID);

        assertThat(savedTask().getAssignedTo()).isNull();
    }

    @Test
    void createTask_ownerNamedAndNobodyHolding_givesThemTheFirstRound() {
        callerIsAMember();
        savesWhatItIsGiven();
        when(groupMemberRepository.findByUid("gm-9")).thenReturn(Optional.of(member(9L)));
        TaskCreateRequest r = createRequest();
        r.setDefaultAssigneeUid("gm-9");

        taskService.createTask(r, CALLER_USER_ID);

        // Naming an owner and leaving the chore in the pool would read as having done nothing.
        assertThat(savedTask().getDefaultAssignee().getIdGroupMember()).isEqualTo(9L);
        assertThat(savedTask().getAssignedTo().getIdGroupMember()).isEqualTo(9L);
    }

    @Test
    void createTask_ownerNamedAndSomebodyElseHolding_leavesThemWithTheFirstRound() {
        callerIsAMember();
        savesWhatItIsGiven();
        when(groupMemberRepository.findByUid("gm-9")).thenReturn(Optional.of(member(9L)));
        when(groupMemberRepository.findByUid("gm-6")).thenReturn(Optional.of(member(6L)));
        TaskCreateRequest r = createRequest();
        r.setDefaultAssigneeUid("gm-9");
        r.setAssignedToUid("gm-6");

        taskService.createTask(r, CALLER_USER_ID);

        // Cover from the very first round: the owner takes it back once this one ends.
        assertThat(savedTask().getAssignedTo().getIdGroupMember()).isEqualTo(6L);
        assertThat(savedTask().getDefaultAssignee().getIdGroupMember()).isEqualTo(9L);
    }

    @Test
    void updateTask_ownerArrivesOnAnOpenRound_fillsItToo() {
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task()));
        when(groupMemberRepository.findByUid("gm-9")).thenReturn(Optional.of(member(9L)));
        savesWhatItIsGiven();
        TaskUpdateRequest r = updateRequest();
        r.setDefaultAssigneeUid("gm-9");

        taskService.updateTask("tsk-1", r, CALLER_USER_ID);

        assertThat(savedTask().getAssignedTo().getIdGroupMember()).isEqualTo(9L);
    }

    @Test
    void updateTask_ownerUnchanged_leavesAnOpenRoundOpen() {
        Task existing = task();
        existing.setDefaultAssignee(member(9L));
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(existing));
        when(groupMemberRepository.findByUid("gm-9")).thenReturn(Optional.of(member(9L)));
        savesWhatItIsGiven();
        TaskUpdateRequest r = updateRequest();
        r.setDefaultAssigneeUid("gm-9");

        taskService.updateTask("tsk-1", r, CALLER_USER_ID);

        // A PUT sends both pickers every time, so filling the round whenever an owner exists would
        // make "John owns this, but this round is open" impossible to ask for.
        assertThat(savedTask().getAssignedTo()).isNull();
        assertThat(savedTask().getDefaultAssignee().getIdGroupMember()).isEqualTo(9L);
    }

    @Test
    void updateTask_ownerFromAnotherHousehold_changesNothingAtAll() {
        Task existing = task();
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(existing));
        when(groupMemberRepository.findByUid("gm-9")).thenReturn(Optional.of(
                member(9L, Group.builder().idGroup(99L).uid("grp-9").build())));
        TaskUpdateRequest r = updateRequest();
        r.setName("Scrub");
        r.setDefaultAssigneeUid("gm-9");

        assertThatThrownBy(() -> taskService.updateTask("tsk-1", r, CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class)
                // Its own message: a form sends both pickers, so the assignee's would not say
                // which of the two the caller got wrong.
                .hasMessage(ErrorMessages.DEFAULT_ASSIGNEE_NOT_FOUND);

        // Resolved before any tracked field moves, so a refused request leaves it untouched.
        assertThat(existing.getName()).isEqualTo("Clean");
        verify(taskRepository, never()).save(any());
    }

    @Test
    void updateTask_everyTrackedField_namesThemAll() {
        TaskUpdateRequest r = updateRequest();
        r.setName("Scrub");
        r.setDescription("the floor");
        r.setPriority(TaskPriority.HIGH);
        r.setRecurrenceType(RecurrenceType.WEEKLY);
        r.setDueDate(LocalDate.now(ZoneOffset.UTC).plusDays(3));
        r.setDueTime(LocalTime.of(18, 0));
        r.setRequiresPhotoProof(true);
        r.setEstimatedTimeMinutes(20);
        r.setAssignedToUid("gm-6");
        r.setDefaultAssigneeUid("gm-9");
        r.setCategoryUid("cat-3");
        r.setTagNames(List.of("Kitchen"));
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task()));
        when(groupMemberRepository.findByUid("gm-6")).thenReturn(Optional.of(member(6L)));
        when(groupMemberRepository.findByUid("gm-9")).thenReturn(Optional.of(member(9L)));
        resolvesTo(tag(7L, "Kitchen"));
        when(categoryRepository.findByUidAndIsActiveTrue("cat-3")).thenReturn(Optional.of(
                Category.builder().idCategory(3L).uid("cat-3").isActive(true).group(group()).build()));
        savesWhatItIsGiven();

        taskService.updateTask("tsk-1", r, CALLER_USER_ID);

        // Every field this endpoint can change, in the order it applies them. The household, the
        // author and the status are absent because an edit cannot touch any of them, and the
        // recurrence pattern because it is re-derived rather than tracked.
        assertThat(capturedChanges().fields()).containsExactly(
                "name", "description", "priority", "recurrenceType", "dueDate", "dueTime",
                "requiresPhotoProof", "estimatedTimeMinutes", "assignedToUid",
                "defaultAssigneeUid", "categoryUid", "tagNames");
    }

    @Test
    void updateTask_everyTrackedField_disclosesOnlyTheSafeValues() {
        TaskUpdateRequest r = updateRequest();
        r.setDescription("the floor");
        r.setPriority(TaskPriority.HIGH);
        r.setEstimatedTimeMinutes(20);
        r.setAssignedToUid("gm-6");
        r.setDefaultAssigneeUid("gm-9");
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task()));
        when(groupMemberRepository.findByUid("gm-6")).thenReturn(Optional.of(member(6L)));
        when(groupMemberRepository.findByUid("gm-9")).thenReturn(Optional.of(member(9L)));
        savesWhatItIsGiven();

        taskService.updateTask("tsk-1", r, CALLER_USER_ID);

        // The tokens and the number carry their values; the text a person typed and either
        // membership's internal id do not.
        assertThat(capturedChanges().entries()).containsExactly(
                AuditFieldChange.withheld("description"),
                new AuditFieldChange("priority", "LOW", "HIGH"),
                new AuditFieldChange("estimatedTimeMinutes", null, "20"),
                AuditFieldChange.withheld("assignedToUid"),
                AuditFieldChange.withheld("defaultAssigneeUid"));
    }

    @Test
    void updateTask_assigneeFromAnotherHousehold_changesNothingAtAll() {
        TaskUpdateRequest r = updateRequest();
        r.setName("Scrub");
        r.setAssignedToUid("gm-6");
        Task existing = task();
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(existing));
        when(groupMemberRepository.findByUid("gm-6"))
                .thenReturn(Optional.of(member(6L, Group.builder().idGroup(77L).build())));

        assertThatThrownBy(() -> taskService.updateTask("tsk-1", r, CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);

        // Resolved before the tracked sets for exactly this reason: a refused reference must not
        // leave the task half-edited.
        assertThat(existing.getName()).isEqualTo("Clean");
        verify(taskRepository, never()).save(any());
    }

    @Test
    void updateTask_recurrenceChanged_reDerivesTheAnchor() {
        TaskUpdateRequest r = updateRequest();
        r.setRecurrenceType(RecurrenceType.MONTHLY);
        LocalDate due = LocalDate.now(ZoneOffset.UTC).plusDays(10);
        r.setDueDate(due);
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task()));
        savesWhatItIsGiven();

        taskService.updateTask("tsk-1", r, CALLER_USER_ID);

        assertThat(savedTask().getRecurrencePattern())
                .containsExactly(Map.entry("dayOfMonth", due.getDayOfMonth()));
    }

    @Test
    void updateTask_assigneeOmitted_handsTheTaskBackToThePool() {
        Task existing = task();
        existing.setAssignedTo(member(6L));
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(existing));
        savesWhatItIsGiven();

        taskService.updateTask("tsk-1", updateRequest(), CALLER_USER_ID);

        assertThat(savedTask().getAssignedTo()).isNull();
    }

    @Test
    void updateTask_deleted_isNotFound() {
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskService.updateTask("tsk-1", updateRequest(), CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void archiveTask_retiresItAndKeepsTheRow() {
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task()));
        savesWhatItIsGiven();

        taskService.archiveTask("tsk-1", CALLER_USER_ID);

        // Archiving is not deleting: the task leaves the board but its history still counts.
        assertThat(savedTask().getStatus()).isEqualTo(TaskStatus.ARCHIVED);
        assertThat(savedTask().getIsActive()).isTrue();
        // Its own action rather than a generic UPDATE, so a feed can show "archived" without
        // reading the changed fields to find out which update this was.
        assertThat(capturedChanges(AuditAction.TASK_ARCHIVED).entries())
                .containsExactly(new AuditFieldChange("status", "TODO", "ARCHIVED"));
    }

    @Test
    void archiveTask_alreadyArchived_writesNoEntry() {
        Task archived = task();
        archived.setStatus(TaskStatus.ARCHIVED);
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(archived));
        savesWhatItIsGiven();

        taskService.archiveTask("tsk-1", CALLER_USER_ID);

        // An empty AuditChanges writes nothing, so archiving twice leaves one entry, not two.
        assertThat(capturedChanges(AuditAction.TASK_ARCHIVED).entries()).isEmpty();
    }

    @Test
    void archiveTask_deleted_isNotFound() {
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskService.archiveTask("tsk-1", CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void deleteTask_marksItInactive() {
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task()));

        taskService.deleteTask("tsk-1", CALLER_USER_ID);

        assertThat(savedTask().getIsActive()).isFalse();
        verify(auditLogService).recordEvent(eq(AuditEntityType.TASK), eq(1L), eq(AuditAction.DELETE),
                any(), any());
    }

    @Test
    void deleteTask_alreadyDeleted_isNotFound() {
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskService.deleteTask("tsk-1", CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getTaskByUid_carriesItsTags() {
        when(taskRepository.findDetailedByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task()));
        taskAlreadyCarries(tag(7L, "Kitchen"));

        // The finder answers with live tags only, which is what keeps a deleted label off the
        // tasks that still have its join rows.
        assertThat(taskService.getTaskByUid("tsk-1").getTags())
                .extracting("name").containsExactly("Kitchen");
    }

    @Test
    void createTask_withTags_attachesEachOne() {
        callerIsAMember();
        savesWhatItIsGiven();
        TaskCreateRequest r = createRequest();
        r.setTagNames(List.of("Kitchen"));
        resolvesTo(tag(7L, "Kitchen"));

        taskService.createTask(r, CALLER_USER_ID);

        assertThat(savedLink().getTag().getIdTag()).isEqualTo(7L);
        assertThat(savedLink().getTask()).isSameAs(savedTask());
    }

    @Test
    void updateTask_tagAdded_insertsOnlyTheNewJoinRow() {
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task()));
        savesWhatItIsGiven();
        taskAlreadyCarries(tag(7L, "Kitchen"));
        resolvesTo(tag(7L, "Kitchen"), tag(8L, "Weekly"));

        taskService.updateTask("tsk-1", updateRequest(), CALLER_USER_ID);

        // The row for Kitchen is left exactly as it was: its date_created is the only record
        // of when the task was tagged.
        assertThat(savedLink().getTag().getIdTag()).isEqualTo(8L);
        verify(taskTagRepository, never()).deleteByTaskIdTaskAndTagIdTag(any(), any());
    }

    @Test
    void updateTask_tagRemoved_deletesOnlyThatJoinRow() {
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task()));
        savesWhatItIsGiven();
        taskAlreadyCarries(tag(7L, "Kitchen"), tag(8L, "Weekly"));
        resolvesTo(tag(7L, "Kitchen"));

        taskService.updateTask("tsk-1", updateRequest(), CALLER_USER_ID);

        verify(taskTagRepository).deleteByTaskIdTaskAndTagIdTag(1L, 8L);
        verify(taskTagRepository, never()).save(any());
    }

    @Test
    void updateTask_tagsOmitted_takesThemAllOff() {
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task()));
        savesWhatItIsGiven();
        taskAlreadyCarries(tag(7L, "Kitchen"));

        taskService.updateTask("tsk-1", updateRequest(), CALLER_USER_ID);

        // An absent field is the task having no tags, the same way an absent assignee hands it
        // back to the pool - this request is the whole state, not a patch of it.
        verify(taskTagRepository).deleteByTaskIdTaskAndTagIdTag(1L, 7L);
        assertThat(capturedChanges().fields()).contains("tagNames");
    }

    @Test
    void updateTask_sameTagsInAnotherOrder_writesNoChange() {
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task()));
        savesWhatItIsGiven();
        taskAlreadyCarries(tag(7L, "Kitchen"), tag(8L, "Weekly"));
        resolvesTo(tag(8L, "Weekly"), tag(7L, "Kitchen"));

        taskService.updateTask("tsk-1", updateRequest(), CALLER_USER_ID);

        assertThat(capturedChanges().fields()).doesNotContain("tagNames");
        verify(taskTagRepository, never()).save(any());
        verify(taskTagRepository, never()).deleteByTaskIdTaskAndTagIdTag(any(), any());
    }

    @Test
    void updateTask_tagsChanged_doesNotKeepWhichOnes() {
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task()));
        savesWhatItIsGiven();
        resolvesTo(tag(7L, "Kitchen"));

        taskService.updateTask("tsk-1", updateRequest(), CALLER_USER_ID);

        // A tag is text a member typed, and a household trail is kept for good.
        assertThat(capturedChanges().entries()).contains(AuditFieldChange.withheld("tagNames"));
    }

    // ---------------------------------------------------------------- claiming and handing on

    private void choreIsLocked(Task task) {
        when(taskRepository.findForUpdateByUid("tsk-1")).thenReturn(Optional.of(task));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(CALLER_USER_ID, GROUP_ID))
                .thenReturn(Optional.of(member(AUTHOR_ID)));
    }

    private AssignTaskRequest assignTo(String memberUid) {
        AssignTaskRequest request = new AssignTaskRequest();
        request.setMemberUid(memberUid);
        return request;
    }

    @Test
    void claimTask_unassignedChore_becomesTheCallers() {
        choreIsLocked(task());
        savesWhatItIsGiven();

        taskService.claimTask("tsk-1", CALLER_USER_ID);

        assertThat(savedTask().getAssignedTo().getIdGroupMember()).isEqualTo(AUTHOR_ID);
        verify(auditLogService).recordEvent(eq(AuditEntityType.TASK), any(), eq(AuditAction.TASK_CLAIMED),
                any(), any(), any());
    }

    @Test
    void claimTask_choreSomebodyAlreadyHas_isRefused() {
        Task task = task();
        task.setAssignedTo(member(77L));
        choreIsLocked(task);

        // Handing a chore on is a different act with a different right behind it, so claiming must
        // not quietly do it.
        assertThatThrownBy(() -> taskService.claimTask("tsk-1", CALLER_USER_ID))
                .isInstanceOf(BusinessRuleException.class);
        verify(taskRepository, never()).save(any());
    }

    @Test
    void claimTask_callerFromAnotherHousehold_isRefused() {
        when(taskRepository.findForUpdateByUid("tsk-1")).thenReturn(Optional.of(task()));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(CALLER_USER_ID, GROUP_ID))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskService.claimTask("tsk-1", CALLER_USER_ID))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void claimTask_always_locksTheRowFirst() {
        choreIsLocked(task());
        savesWhatItIsGiven();

        taskService.claimTask("tsk-1", CALLER_USER_ID);

        // Two people claiming at once would otherwise both read it as unassigned.
        verify(taskRepository).findForUpdateByUid("tsk-1");
        verify(taskRepository, never()).findByUidAndIsActiveTrue(any());
    }

    @Test
    void claimTask_deletedTask_isNotFound() {
        when(taskRepository.findForUpdateByUid("tsk-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskService.claimTask("tsk-1", CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void assignTask_aMemberOfTheHousehold_getsTheChore() {
        Task task = task();
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task));
        when(groupMemberRepository.findByUid("gm-5")).thenReturn(Optional.of(member(AUTHOR_ID)));
        callerIsAMember(task);
        savesWhatItIsGiven();

        taskService.assignTask("tsk-1", assignTo("gm-5"), CALLER_USER_ID);

        assertThat(savedTask().getAssignedTo().getIdGroupMember()).isEqualTo(AUTHOR_ID);
        verify(auditLogService).recordEvent(eq(AuditEntityType.TASK), any(), eq(AuditAction.TASK_ASSIGNED),
                any(), any(), any());
    }

    @Test
    void assignTask_noMemberNamed_releasesItBackToThePool() {
        Task task = task();
        task.setAssignedTo(member(AUTHOR_ID));
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task));
        callerIsAMember(task);
        savesWhatItIsGiven();

        taskService.assignTask("tsk-1", assignTo(null), CALLER_USER_ID);

        // The only way to put a chore down without giving it to somebody else.
        assertThat(savedTask().getAssignedTo()).isNull();
    }

    @Test
    void updateTask_theSameHolderSentBackUnchanged_tellsNobodyItWasAssigned() {
        Task existing = task();
        existing.setAssignedTo(member(5L));
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(existing));
        when(groupMemberRepository.findByUid("gm-5")).thenReturn(Optional.of(member(5L)));
        savesWhatItIsGiven();
        TaskUpdateRequest r = updateRequest();
        r.setName("Clean the windows");
        r.setAssignedToUid("gm-5");

        taskService.updateTask("tsk-1", r, CALLER_USER_ID);

        // A PUT carries the whole task, so the holder arrives unchanged on most edits. Raising
        // here would tell somebody their task was assigned to them every time its name was fixed.
        verify(taskNotifications, never()).assigned(any(), any(), any());
        verify(taskNotifications, never()).unassigned(any(), any(), any());
        verify(taskNotifications).updated(eq(existing), any(), anyList());
    }

    @Test
    void updateTask_theHolderMoving_tellsBothOfThem() {
        Task existing = task();
        existing.setAssignedTo(member(9L));
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(existing));
        when(groupMemberRepository.findByUid("gm-5")).thenReturn(Optional.of(member(5L)));
        savesWhatItIsGiven();
        TaskUpdateRequest r = updateRequest();
        r.setAssignedToUid("gm-5");

        taskService.updateTask("tsk-1", r, CALLER_USER_ID);

        verify(taskNotifications).unassigned(eq(existing), any(), argThat(m -> "gm-9".equals(m.getUid())));
        verify(taskNotifications).assigned(eq(existing), any(), argThat(m -> "gm-5".equals(m.getUid())));
    }

    @Test
    void createTask_assignedToSomebody_tellsThem() {
        callerIsAMember();
        when(groupMemberRepository.findByUid("gm-5")).thenReturn(Optional.of(member(5L)));
        savesWhatItIsGiven();
        TaskCreateRequest r = createRequest();
        r.setAssignedToUid("gm-5");

        taskService.createTask(r, CALLER_USER_ID);

        // A task created already belonging to somebody is as much an assignment as handing one
        // over later, and it was the only path that said nothing.
        verify(taskNotifications).assigned(any(), any(), argThat(m -> "gm-5".equals(m.getUid())));
    }

    @Test
    void createTask_belongingToNobody_tellsNobody() {
        callerIsAMember();
        savesWhatItIsGiven();

        taskService.createTask(createRequest(), CALLER_USER_ID);

        verifyNoInteractions(taskNotifications);
    }

    @Test
    void assignTask_memberNamed_tellsThePersonItWasGivenTo() {
        Task task = task();
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task));
        when(groupMemberRepository.findByUid("gm-5")).thenReturn(Optional.of(member(5L)));
        callerIsAMember(task);
        savesWhatItIsGiven();

        taskService.assignTask("tsk-1", assignTo("gm-5"), CALLER_USER_ID);

        verify(taskNotifications).assigned(eq(task), any(), argThat(m -> "gm-5".equals(m.getUid())));
    }

    @Test
    void assignTask_takenOffSomebody_tellsThemItIsNoLongerTheirs() {
        Task task = task();
        task.setAssignedTo(member(9L));
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task));
        when(groupMemberRepository.findByUid("gm-5")).thenReturn(Optional.of(member(5L)));
        callerIsAMember(task);
        savesWhatItIsGiven();

        taskService.assignTask("tsk-1", assignTo("gm-5"), CALLER_USER_ID);

        // Both halves, to different people: whoever has it now, and whoever had it before.
        verify(taskNotifications).unassigned(eq(task), any(), argThat(m -> "gm-9".equals(m.getUid())));
        verify(taskNotifications).assigned(eq(task), any(), argThat(m -> "gm-5".equals(m.getUid())));
    }

    @Test
    void assignTask_noMemberNamed_tellsOnlyWhoeverHadIt() {
        Task task = task();
        task.setAssignedTo(member(AUTHOR_ID));
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task));
        callerIsAMember(task);
        savesWhatItIsGiven();

        taskService.assignTask("tsk-1", assignTo(null), CALLER_USER_ID);

        // A release names nobody to give it to, so there is nobody to tell it is theirs - but the
        // person it was taken from is still owed the other half.
        verify(taskNotifications).unassigned(eq(task), any(), any());
        verify(taskNotifications, never()).assigned(any(), any(), any());
    }

    @Test
    void assignTask_memberOfAnotherHousehold_isNotFound() {
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task()));
        when(groupMemberRepository.findByUid("gm-outside")).thenReturn(Optional.of(
                member(77L, Group.builder().idGroup(999L).build())));

        // A reference into another household is as absent as one that never existed.
        assertThatThrownBy(() -> taskService.assignTask("tsk-1", assignTo("gm-outside"), CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(taskRepository, never()).save(any());
        verifyNoInteractions(taskNotifications);
    }

    @Test
    void assignTask_deletedTask_isNotFound() {
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskService.assignTask("tsk-1", assignTo("gm-5"), CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }
    @Test
    void deleteTask_always_releasesItsReferencePhoto() {
        Task task = task();
        task.setPhotoUid("upl-1");
        when(taskRepository.findByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task));

        taskService.deleteTask("tsk-1", CALLER_USER_ID);

        // Nothing reads a deleted chore's picture again, so the object should not stay paid for.
        verify(uploadService).releaseTaskPhoto(task);
    }

    @Test
    void createTask_always_attachesItsPhotoBeforeTheInsert() {
        TaskCreateRequest request = createRequest();
        request.setPhotoUid("upl-1");
        callerIsAMember();
        savesWhatItIsGiven();
        when(uploadService.attachTaskPhoto(eq("upl-1"), any(Task.class), eq(CALLER_USER_ID)))
                .thenReturn("upl-1");

        taskService.createTask(request, CALLER_USER_ID);

        // One insert, not two: the attach needs the household and the current photo, neither of
        // which waits on an id.
        verify(taskRepository, times(1)).save(any(Task.class));
    }

    // ---------------------------------------------------------------- nudging

    private Task nudgeableTask(GroupMember assignee) {
        Task task = task();
        task.setAssignedTo(assignee);
        when(taskRepository.findDetailedByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.of(task));
        return task;
    }

    @Test
    void nudge_aTaskSomebodyElseIsHolding_tellsTheHolder() {
        GroupMember holder = member(77L);
        Task task = nudgeableTask(holder);

        taskService.nudge("tsk-1", CALLER_USER_ID);

        verify(taskNotifications).nudged(eq(task),
                argThat(actor -> AUTHOR_ID.equals(actor.getIdGroupMember())), eq(holder));
    }

    @Test
    void nudge_always_writesNothingAtAll() {
        nudgeableTask(member(77L));

        taskService.nudge("tsk-1", CALLER_USER_ID);

        // Nothing about the task moves, and the trail records changes to the task rather than
        // who asked about it - the holder's own notification already names the nudger.
        verify(taskRepository, never()).save(any());
        verifyNoInteractions(auditLogService);
    }

    @Test
    void nudge_taskNobodyIsHolding_isRefused() {
        nudgeableTask(null);

        // A nudge says the task is yours and it is waiting, so it needs somebody to be waiting
        // on. The fix is to assign it, which the code says.
        assertThatThrownBy(() -> taskService.nudge("tsk-1", CALLER_USER_ID))
                .isInstanceOf(BusinessRuleException.class)
                .hasFieldOrPropertyWithValue("code", ErrorCodes.TASK_NOT_ASSIGNED);
        verifyNoInteractions(taskNotifications);
    }

    @Test
    void nudge_taskThatIsNoLongerWaiting_isRefused() {
        Task task = nudgeableTask(member(77L));
        task.setStatus(TaskStatus.ARCHIVED);

        assertThatThrownBy(() -> taskService.nudge("tsk-1", CALLER_USER_ID))
                .isInstanceOf(BusinessRuleException.class)
                .hasFieldOrPropertyWithValue("code", ErrorCodes.TASK_NOT_OPEN);
        verifyNoInteractions(taskNotifications);
    }

    @Test
    void nudge_taskTheCallerIsHoldingThemselves_isRefused() {
        nudgeableTask(member(AUTHOR_ID));

        assertThatThrownBy(() -> taskService.nudge("tsk-1", CALLER_USER_ID))
                .isInstanceOf(BusinessRuleException.class)
                .hasFieldOrPropertyWithValue("code", ErrorCodes.TASK_NUDGE_SELF);
        verifyNoInteractions(taskNotifications);
    }

    @Test
    void nudge_callerFromAnotherGroup_isRefused() {
        nudgeableTask(member(77L));
        when(groupMemberRepository.findByUserIdUserAndGroupIdGroup(CALLER_USER_ID, GROUP_ID))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskService.nudge("tsk-1", CALLER_USER_ID))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(taskNotifications);
    }

    @Test
    void nudge_deletedTask_isNotFound() {
        when(taskRepository.findDetailedByUidAndIsActiveTrue("tsk-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> taskService.nudge("tsk-1", CALLER_USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
