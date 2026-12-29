package com.tasklean.api.domain.group.dto;

import com.tasklean.api.common.validation.FieldLimits;
import com.tasklean.api.common.validation.ValidTimeZone;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class GroupRequest {

    @NotBlank
    @Size(min = 1, max = FieldLimits.GROUP_NAME)
    private String name;

    @Size(max = FieldLimits.DESCRIPTION)
    private String description;

    /** The uid of an upload of yours, already PUT to the bucket; null clears the picture. */
    @Size(max = FieldLimits.UID)
    private String photoUid;

    /**
     * The group's own clock, as an IANA name. Required on both create and update, a PUT carrying
     * the whole group - so send the group's current zone when editing anything else, or an admin
     * working from another country moves the whole group's clock.
     */
    @NotBlank
    @Size(min = 1, max = FieldLimits.TIME_ZONE)
    @ValidTimeZone
    private String timeZone;

    /**
     * Whether correcting the time zone should keep every outstanding task reading at the time of
     * day it reads at now, by rewriting the stored moments. Absent means no, and the moments then
     * stay put so each task reads at a different hour. Ignored on create, there being no tasks yet,
     * and whenever the zone is unchanged.
     */
    private Boolean keepTaskTimes;
}
