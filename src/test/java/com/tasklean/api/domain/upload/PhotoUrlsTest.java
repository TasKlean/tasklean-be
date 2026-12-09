package com.tasklean.api.domain.upload;

import com.tasklean.api.common.storage.ObjectStorage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Proves a page's pictures are signed only where they really hang on the household the read was
 * authorized for, and that the lookup costs one query however many rows the page holds.
 */
@ExtendWith(MockitoExtension.class)
class PhotoUrlsTest {

    @Mock
    private UploadRepository uploadRepository;

    @Mock
    private ObjectStorage objectStorage;

    // Not a mock: the rule is what is being tested through this, and it needs no collaborator.
    private final UploadVisibility uploadVisibility = new UploadVisibility(null);

    private PhotoUrls photoUrls;

    private static final Long GROUP_ID = 10L;

    private PhotoUrls subject() {
        if (photoUrls == null) {
            photoUrls = new PhotoUrls(uploadRepository, uploadVisibility, objectStorage);
        }
        return photoUrls;
    }

    private Upload upload(String uid, UploadStatus status, Long groupId) {
        return Upload.builder()
                .uid(uid)
                .status(status)
                .purpose(UploadPurpose.TASK_PHOTO)
                .groupId(groupId)
                .storageKey("task-photo/" + uid + ".png")
                .build();
    }

    @Test
    void signedUrls_signsOnlyWhatIsAttachedToThatHousehold() {
        when(uploadRepository.findByUidIn(any())).thenReturn(List.of(
                upload("mine", UploadStatus.ATTACHED, GROUP_ID),
                upload("pending", UploadStatus.PENDING, GROUP_ID),
                upload("elsewhere", UploadStatus.ATTACHED, 99L),
                upload("homeless", UploadStatus.ATTACHED, null)));
        when(objectStorage.presignDownload(anyString())).thenReturn("https://signed");

        Map<String, String> urls = subject().signedUrls(
                List.of("mine", "pending", "elsewhere", "homeless"), GROUP_ID);

        assertThat(urls).containsOnlyKeys("mine");
    }

    @Test
    void signedUrls_aPageOfRowsWithNoPictures_asksTheDatabaseNothing() {
        Map<String, String> urls = subject().signedUrls(Arrays.asList(null, null, null), GROUP_ID);

        assertThat(urls).isEmpty();
        verifyNoInteractions(uploadRepository, objectStorage);
    }

    @Test
    void signedUrls_anEmptyAnswer_stillToleratesARowWithNoPicture() {
        Map<String, String> urls = subject().signedUrls(List.of(), GROUP_ID);

        // A caller looks every row up, including the ones holding null - Map.of() would throw.
        assertThat(urls.get(null)).isNull();
    }

    @Test
    void signedUrls_theSameUidTwice_isLookedUpOnce() {
        when(uploadRepository.findByUidIn(Set.of("mine")))
                .thenReturn(List.of(upload("mine", UploadStatus.ATTACHED, GROUP_ID)));
        when(objectStorage.presignDownload(anyString())).thenReturn("https://signed");

        Map<String, String> urls = subject().signedUrls(List.of("mine", "mine", "mine"), GROUP_ID);

        assertThat(urls).hasSize(1);
    }

    @Test
    void signedUrls_noHousehold_signsNothing() {
        Map<String, String> urls = subject().signedUrls(List.of("mine"), null);

        assertThat(urls).isEmpty();
        verifyNoInteractions(uploadRepository, objectStorage);
    }

    @Test
    void signedUrl_aRowWithNoPicture_isNullWithoutAsking() {
        assertThat(subject().signedUrl(null, GROUP_ID)).isNull();
        verifyNoInteractions(uploadRepository, objectStorage);
    }

    @Test
    void signedUrl_aPictureOfAnotherHousehold_isNull() {
        when(uploadRepository.findByUidIn(Set.of("elsewhere")))
                .thenReturn(List.of(upload("elsewhere", UploadStatus.ATTACHED, 99L)));

        assertThat(subject().signedUrl("elsewhere", GROUP_ID)).isNull();
        verifyNoInteractions(objectStorage);
    }
}
