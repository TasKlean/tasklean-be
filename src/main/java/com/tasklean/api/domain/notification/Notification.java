package com.tasklean.api.domain.notification;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.user.User;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;

/**
 * One in-app notification: that an event reached somebody, and what the occurrence was. The record
 * every notification leaves behind, written whatever the channels say, so a tapped push always
 * opens onto something.
 */
@Entity
@Table(name = "notification")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Notification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id_notification")
    private Long idNotification;

    // How the API addresses this notification, its primary key staying internal.
    @Column(name = "uid", unique = true, nullable = false, length = 500)
    private String uid;

    // A plain string, not an enum: the catalog is meant to grow and shrink, and a retired event
    // must still read rather than make somebody's whole list unreadable.
    @Column(name = "event", nullable = false, length = 50)
    private String event;

    // The occurrence as it read at the time, so a renamed or deleted task cannot rewrite what
    // somebody already received. No prose - the client renders the sentence.
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "context", nullable = false, columnDefinition = "jsonb")
    private NotificationContext context;

    @Builder.Default
    @Column(name = "is_read", nullable = false)
    private Boolean isRead = false;

    // Whether this row's recipient is the person the event is about, answered as the row is
    // written - the only moment both uids are to hand - and stored for the reason the context is.
    @Builder.Default
    @Column(name = "about_recipient", nullable = false)
    private Boolean aboutRecipient = false;

    @Column(name = "read_at")
    private LocalDateTime readAt;

    @CreationTimestamp
    @Column(name = "date_created", nullable = false, updatable = false)
    private LocalDateTime dateCreated;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;
}
