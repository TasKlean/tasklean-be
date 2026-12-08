package com.tasklean.api.domain.upload;

import com.tasklean.api.common.storage.ObjectStorage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Signs read URLs for the photos hanging on one household's rows, so a page of chores carries its
 * pictures rather than sending the client back for each one.
 *
 * <p>Its own component because the work has a different shape from the services that use it: one
 * lookup for a whole page, whatever the page is of.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PhotoUrls {

    private final UploadRepository uploadRepository;
    private final UploadVisibility uploadVisibility;
    private final ObjectStorage objectStorage;

    /**
     * Signs a read URL for each photo that really belongs to the given household.
     *
     * <p>A uid that is unknown, still pending, already swept or attached to another household is
     * left out: the caller has been authorized for this household, not for whatever else a
     * pointer might name.
     *
     * @param photoUids the photo uids off the rows being answered; nulls and repeats are fine
     * @param groupId   the household the read was authorized for
     * @return a URL per uid that could be signed, empty if none could
     */
    public Map<String, String> signedUrls(Collection<String> photoUids, Long groupId) {
        Set<String> wanted = new LinkedHashSet<>();
        for (String uid : photoUids) {
            if (uid != null && !uid.isBlank()) {
                wanted.add(uid);
            }
        }
        // Never run empty: Postgres refuses an `in ()` outright, and a page of chores with no
        // pictures on it is the common case, not the exception.
        if (wanted.isEmpty() || groupId == null) {
            // Not Map.of(): a caller looks every row up, and a row with no picture looks up null,
            // which Map.of() answers with a NullPointerException rather than a miss.
            return Collections.emptyMap();
        }

        Map<String, String> urls = new LinkedHashMap<>();
        for (Upload upload : uploadRepository.findByUidIn(wanted)) {
            if (uploadVisibility.attachedToGroup(upload, groupId)) {
                urls.put(upload.getUid(), objectStorage.presignDownload(upload.getStorageKey()));
            }
        }

        // Counts alone: a signed URL is a credential, never a log line.
        log.debug("Photo urls signed: asked={} signed={}", wanted.size(), urls.size());
        return urls;
    }

    /**
     * Signs a read URL for one photo, for a row answered on its own.
     *
     * @param photoUid the photo's uid, or {@code null} where the row has none
     * @param groupId  the household the read was authorized for
     * @return the signed URL, or {@code null} if there is none to sign
     */
    public String signedUrl(String photoUid, Long groupId) {
        if (photoUid == null || photoUid.isBlank()) {
            return null;
        }
        return signedUrls(Set.of(photoUid), groupId).get(photoUid);
    }
}
