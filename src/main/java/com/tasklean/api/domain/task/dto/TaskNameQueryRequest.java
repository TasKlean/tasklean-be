package com.tasklean.api.domain.task.dto;

import com.tasklean.api.common.validation.FieldLimits;
import jakarta.validation.constraints.Size;
import lombok.*;

/**
 * How a caller may narrow a household's chore-name list. The list is capped rather than paged, so
 * a search is what narrows it - a picker is typed into, not scrolled through.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class TaskNameQueryRequest {

    /** The most names one call answers with. Beyond this, the caller narrows the search. */
    public static final int MAX_RESULTS = 25;

    /** Matched case-insensitively anywhere in a chore's name. Omitted, the first names come back. */
    @Size(max = FieldLimits.SEARCH_TEXT)
    private String q;
}
