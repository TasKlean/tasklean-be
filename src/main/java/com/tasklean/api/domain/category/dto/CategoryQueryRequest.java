package com.tasklean.api.domain.category.dto;

import com.tasklean.api.common.RecordStatus;
import lombok.*;

/**
 * Which of a household's categories to list. Bound as an object rather than a loose parameter, so
 * the narrowing has somewhere to grow without changing the signature.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class CategoryQueryRequest {

    /**
     * Which categories to return. Omitted, the household's live ones - {@code ALL} also returns
     * the deleted ones, which is how a client names a category on an audit entry after it is gone.
     */
    private RecordStatus status = RecordStatus.ACTIVE;
}
