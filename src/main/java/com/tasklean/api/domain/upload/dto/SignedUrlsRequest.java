package com.tasklean.api.domain.upload.dto;

import com.tasklean.api.common.validation.FieldLimits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.*;

import java.util.List;

/**
 * The images a caller wants read URLs for. Bounded rather than open-ended: one screen's worth is
 * the point, and a cap makes an absurd batch a 400 before anything is signed.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class SignedUrlsRequest {

    /** The uploads' public uids. Repeats are signed once; nothing is promised about order. */
    @NotEmpty
    @Size(min = 1, max = FieldLimits.SIGN_BATCH)
    private List<@NotBlank @Size(min = 1, max = FieldLimits.UID) String> uids;
}
