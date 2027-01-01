package com.tasklean.api.domain.task;

import com.tasklean.api.common.BaseEntity;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.category.Category;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Map;

@Entity
@Table(name = "task")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Task extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id_task")
    private Long idTask;

    @Column(name = "uid", unique = true, nullable = false, length = 500)
    private String uid;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "description", columnDefinition = "TEXT")
    private String description;

    @Column(name = "photo_uid", length = 100)
    private String photoUid;

    @Enumerated(EnumType.STRING)
    @Column(name = "priority", length = 50)
    private TaskPriority priority;

    @Enumerated(EnumType.STRING)
    @Column(name = "recurrence_type", length = 50)
    private RecurrenceType recurrenceType;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "recurrence_pattern", columnDefinition = "jsonb")
    private Map<String, Object> recurrencePattern;

    @Column(name = "due_date")
    private LocalDate dueDate;

    // Null is the absence itself - the task is due that day with no time of day attached.
    @Column(name = "due_time")
    private LocalTime dueTime;

    @Builder.Default
    @Column(name = "requires_photo_proof", nullable = false)
    private Boolean requiresPhotoProof = false;

    @Column(name = "estimated_time_minutes")
    private Integer estimatedTimeMinutes;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 50)
    private TaskStatus status;

    @Builder.Default
    @Column(name = "is_active", nullable = false)
    private Boolean isActive = true;

    @Column(name = "date_completed")
    private LocalDateTime dateCompleted;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "group_id", nullable = false)
    private Group group;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "created_by", nullable = false)
    private GroupMember createdBy;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "assigned_to")
    private GroupMember assignedTo;

    /** Whose chore this normally is. A round ending hands {@link #assignedTo} back to it. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "default_assignee")
    private GroupMember defaultAssignee;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "category_id")
    private Category category;
}