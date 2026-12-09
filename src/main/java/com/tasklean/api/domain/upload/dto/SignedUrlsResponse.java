package com.tasklean.api.domain.upload.dto;

import lombok.*;

import java.util.Map;

/**
 * Read URLs for several images at once, by uid. Every URL in one answer was signed together, so
 * they share the one lifetime rather than carrying it each.
 *
 * <p>A uid that could not be signed for is simply absent - unknown, swept and not-the-caller's all
 * look the same, so a batch cannot be used to find out which.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SignedUrlsResponse {

    private Map<String, String> urls;
    private long expiresInSeconds;
}
