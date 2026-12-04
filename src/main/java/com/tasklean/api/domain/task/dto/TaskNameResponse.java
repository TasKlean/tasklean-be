package com.tasklean.api.domain.task.dto;

import com.tasklean.api.domain.task.Task;
import lombok.*;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TaskNameResponse {

    private String uid;
    private String name;
    private Boolean isActive;

    public static TaskNameResponse from(Task task) {
        return TaskNameResponse.builder()
                .uid(task.getUid())
                .name(task.getName())
                .isActive(task.getIsActive())
                .build();
    }
}
