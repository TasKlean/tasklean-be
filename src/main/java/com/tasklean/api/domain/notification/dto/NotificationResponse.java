package com.tasklean.api.domain.notification.dto;

import com.tasklean.api.domain.notification.Notification;
import lombok.*;

import java.time.LocalDateTime;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class NotificationResponse {

    private String uid;
    private String type;
    private String title;
    private String message;
    private Boolean isRead;
    private LocalDateTime readAt;
    private LocalDateTime dateCreated;
    // No recipient: every notification endpoint is self-scoped, so it could only name the caller.
    private String createdByUid;
    private String taskUid;
    private String groupUid;

    public static NotificationResponse from(Notification notification) {
        return NotificationResponse.builder()
                .uid(notification.getUid())
                .type(notification.getType())
                .title(notification.getTitle())
                .message(notification.getMessage())
                .isRead(notification.getIsRead())
                .readAt(notification.getReadAt())
                .dateCreated(notification.getDateCreated())
                .createdByUid(notification.getCreatedBy() != null ? notification.getCreatedBy().getUid() : null)
                .taskUid(notification.getTask() != null ? notification.getTask().getUid() : null)
                .groupUid(notification.getGroup() != null ? notification.getGroup().getUid() : null)
                .build();
    }
}
