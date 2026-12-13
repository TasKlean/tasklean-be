package com.tasklean.api.domain.notification.dto;

import com.tasklean.api.common.validation.FieldLimits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** What a caller may ask of their notification list. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class NotificationQueryRequest {

    /** Opaque, from the previous page's {@code nextCursor}. Absent for the first page. */
    @Size(max = FieldLimits.CURSOR)
    private String cursor;

    /** Only the unread ones, for a client that keeps the read ones out of its dropdown. */
    private Boolean unreadOnly;

    @Min(1)
    @Max(FieldLimits.PAGE_SIZE)
    private Integer limit = FieldLimits.NOTIFICATION_PAGE_SIZE;
}
