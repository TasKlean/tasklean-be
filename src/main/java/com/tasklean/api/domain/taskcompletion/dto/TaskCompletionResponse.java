package com.tasklean.api.domain.taskcompletion.dto;

import com.tasklean.api.domain.task.Task;
import com.tasklean.api.domain.task.TaskStatus;
import com.tasklean.api.domain.taskcompletion.TaskCompletion;
import com.tasklean.api.domain.taskcompletion.TaskOutcome;
import com.tasklean.api.domain.groupmember.dto.MemberSummaryResponse;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskCompletionResponse {

    private String uid;
    private LocalDate dueDate;
    private TaskOutcome outcome;
    private String completionPhotoUid;

    /**
     * A short-lived URL the proof picture can be read from, signed into this answer because the
     * read that produced it already proved the right to see it. Null where there is none, or
     * where it could not be signed. Never stored - it expires.
     */
    private String photoSignedUrl;
    private String completionNote;
    private Integer minutes;
    private LocalDateTime dateCompleted;
    private LocalDateTime dateCreated;

    /** The chore this round belongs to. */
    private String taskUid;
    private String taskName;
    private MemberSummaryResponse attributedTo;

    /**
     * Where the task stands now that this instance is recorded. Carried on the action's own answer
     * so a client need not re-read the task to redraw the card it just acted on.
     */
    private TaskStatus taskStatus;
    private LocalDate taskDueDate;
    private LocalTime taskDueTime;

    /**
     * Maps one round.
     *
     * @param completion     the round
     * @param photoSignedUrl a read URL for its proof picture, or {@code null} for none
     * @return the response
     */
    public static TaskCompletionResponse from(TaskCompletion completion, String photoSignedUrl) {
        return base(completion, photoSignedUrl).build();
    }

    /**
     * The instance plus the state its task was left in - the answer to completing or skipping.
     *
     * @param completion     the instance just recorded
     * @param task           the task as this round left it
     * @param photoSignedUrl a read URL for its proof picture, or {@code null} for none
     * @return the response
     */
    public static TaskCompletionResponse withTaskState(TaskCompletion completion, Task task,
                                                      String photoSignedUrl) {
        return base(completion, photoSignedUrl)
                .taskStatus(task.getStatus())
                .taskDueDate(task.getDueDate())
                .taskDueTime(task.getDueTime())
                .build();
    }

    private static TaskCompletionResponseBuilder base(TaskCompletion completion,
                                                      String photoSignedUrl) {
        return TaskCompletionResponse.builder()
                .uid(completion.getUid())
                .dueDate(completion.getDueDate())
                .outcome(completion.getOutcome())
                .completionPhotoUid(completion.getCompletionPhotoUid())
                .photoSignedUrl(photoSignedUrl)
                .completionNote(completion.getCompletionNote())
                .minutes(completion.getMinutes())
                .dateCompleted(completion.getDateCompleted())
                .dateCreated(completion.getDateCreated())
                .taskUid(completion.getTask().getUid())
                .taskName(completion.getTask().getName())
                .attributedTo(MemberSummaryResponse.from(completion.getAttributedTo()));
    }

}
