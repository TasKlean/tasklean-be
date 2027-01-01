package com.tasklean.api.domain.task.dto;

import com.tasklean.api.domain.tag.Tag;
import com.tasklean.api.domain.tag.dto.TagResponse;
import com.tasklean.api.domain.task.RecurrenceType;
import com.tasklean.api.domain.task.Task;
import com.tasklean.api.domain.task.TaskPriority;
import com.tasklean.api.domain.task.TaskDue;
import com.tasklean.api.domain.task.TaskStatus;
import com.tasklean.api.domain.groupmember.dto.MemberSummaryResponse;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

/**
 * A task as returned by the API. Carries the people behind its author and assignee rather than
 * ids, so a client can render it without a second call. Its tags are passed in rather than read
 * off the task: they live in their own join table, which a task entity deliberately knows
 * nothing about.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskResponse {

    private String uid;
    private String name;
    private String description;
    private TaskPriority priority;
    private RecurrenceType recurrenceType;
    private LocalDate dueDate;

    /** Null where no time of day was chosen, which means the task is due sometime that day. */
    private LocalTime dueTime;
    private Boolean requiresPhotoProof;

    private String photoUid;

    /**
     * A short-lived URL the picture can be read from, signed into this answer because the read
     * that produced it already proved the right to see it. Null where there is no picture, or
     * where it could not be signed. Never stored - it expires.
     */
    private String photoSignedUrl;
    private Integer estimatedTimeMinutes;
    private TaskStatus status;
    private LocalDateTime dateCreated;
    private LocalDateTime dateUpdated;
    private LocalDateTime dateCompleted;
    private String groupUid;
    private MemberSummaryResponse createdBy;
    private MemberSummaryResponse assignedTo;

    /** Whose chore it normally is; who gets it back when a round ends. */
    private MemberSummaryResponse defaultAssignee;
    private String categoryUid;
    private List<TagResponse> tags;

    /** Derived, never stored: a stored flag is wrong from the due moment until something writes. */
    private Boolean overdue;

    /**
     * Maps one chore.
     *
     * @param task           the chore
     * @param tags           its tags
     * @param now            the instant overdue is judged against
     * @param photoSignedUrl a read URL for its picture, or {@code null} for none
     * @return the response
     */
    public static TaskResponse from(Task task, List<Tag> tags, LocalDateTime now,
                                    String photoSignedUrl) {
        return TaskResponse.builder()
                .uid(task.getUid())
                .name(task.getName())
                .description(task.getDescription())
                .priority(task.getPriority())
                .recurrenceType(task.getRecurrenceType())
                .dueDate(task.getDueDate())
                .dueTime(task.getDueTime())
                .requiresPhotoProof(task.getRequiresPhotoProof())
                .photoUid(task.getPhotoUid())
                .photoSignedUrl(photoSignedUrl)
                .estimatedTimeMinutes(task.getEstimatedTimeMinutes())
                .status(task.getStatus())
                .dateCreated(task.getDateCreated())
                .dateUpdated(task.getDateUpdated())
                .dateCompleted(task.getDateCompleted())
                .groupUid(task.getGroup().getUid())
                .createdBy(MemberSummaryResponse.from(task.getCreatedBy()))
                .assignedTo(MemberSummaryResponse.from(task.getAssignedTo()))
                .defaultAssignee(MemberSummaryResponse.from(task.getDefaultAssignee()))
                .categoryUid(task.getCategory() != null ? task.getCategory().getUid() : null)
                .tags(tags.stream().map(TagResponse::from).toList())
                .overdue(overdue(task, now))
                .build();
    }


    // Only a task still waiting to be done can be late, and an undated one has nothing to be late
    // for. What "past" means is TaskDue's, shared with the board's filter and the sweep.
    private static boolean overdue(Task task, LocalDateTime localNow) {
        return TaskStatus.OPEN.contains(task.getStatus())
                && TaskDue.isPast(task.getDueDate(), task.getDueTime(), localNow);
    }
}
