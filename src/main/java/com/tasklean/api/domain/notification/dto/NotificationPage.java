package com.tasklean.api.domain.notification.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.List;

/**
 * One page of the caller's notifications. Cursor-paged: a notification list only ever grows at the
 * end a page count would start from, and the dropdown reads the newest few.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class NotificationPage {

    /** The notifications, newest first. */
    private List<NotificationResponse> items;

    /** Pass as {@code cursor} to get the next page. {@code null} means this page is the last. */
    private String nextCursor;

    /** How many unread notifications the caller has, pages included. */
    private long unread;
}
