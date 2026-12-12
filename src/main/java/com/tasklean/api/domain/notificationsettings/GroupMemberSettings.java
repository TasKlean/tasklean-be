package com.tasklean.api.domain.notificationsettings;

import com.tasklean.api.common.BaseEntity;
import com.tasklean.api.domain.groupmember.GroupMember;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * What one person keeps for one group. Mirrors {@code user_settings} at membership scope, so a
 * second per-membership preference becomes another column here rather than another table.
 */
@Entity
@Table(name = "group_member_settings")
// One row, several sections, and in time more than one writer: without this Hibernate writes
// every column, so a save of one section would revert a concurrent save of another.
@DynamicUpdate
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class GroupMemberSettings extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id_group_member_settings")
    private Long idGroupMemberSettings;

    // One row per membership: @ManyToOne with a unique join column, keeping the codebase's
    // @ManyToOne-only relationship style while the DB constraint enforces the 1:1.
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "group_member_id", nullable = false, unique = true)
    private GroupMember groupMember;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "notifications", columnDefinition = "jsonb")
    private MemberNotificationSettings notifications;
}
