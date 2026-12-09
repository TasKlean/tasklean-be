package com.tasklean.api.domain.upload;

import com.tasklean.api.auth.jwt.AuthPrincipal;
import com.tasklean.api.common.exception.InvalidRequestException;
import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.common.storage.ObjectStorage;
import com.tasklean.api.common.storage.StoredObject;
import com.tasklean.api.config.StorageProperties;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupRepository;
import com.tasklean.api.domain.upload.dto.UploadRequest;
import com.tasklean.api.domain.user.User;
import com.tasklean.api.domain.task.Task;
import com.tasklean.api.domain.task.TaskRepository;
import com.tasklean.api.domain.user.UserRepository;
import com.tasklean.api.domain.user.UserRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UploadServiceTest {

    @Mock
    private UploadRepository uploadRepository;

    @Mock
    private GroupRepository groupRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private TaskRepository taskRepository;

    @Mock
    private UploadVisibility uploadVisibility;

    @Mock
    private ObjectStorage objectStorage;

    // Not a mock: the TTLs it carries are what the response reports, so the real binding is used.
    private final StorageProperties storageProperties = new StorageProperties();

    private UploadService uploadService;

    private static final Long GROUP_ID = 10L;
    private static final Long USER_ID = 1L;
    private static final String GROUP_UID = "group-uid";
    private static final String UPLOAD_UID = "upload-uid";
    private static final String USER_UID = "user-uid";
    private static final String KEY = "group-photo/x.png";

    @BeforeEach
    void setUp() {
        storageProperties.setUploadTtl(Duration.ofMinutes(5));
        storageProperties.setDownloadTtl(Duration.ofMinutes(15));
        uploadService = new UploadService(uploadRepository, groupRepository, userRepository,
                taskRepository, uploadVisibility, objectStorage, storageProperties, Clock.systemUTC());
    }

    private void stubTargetAndSave() {
        when(groupRepository.findByUidAndIsActiveTrue(GROUP_UID))
                .thenReturn(Optional.of(Group.builder().idGroup(GROUP_ID).uid(GROUP_UID).build()));
        when(uploadRepository.save(any(Upload.class))).thenAnswer(i -> i.getArgument(0));
    }

    private UploadRequest request(String contentType, long sizeBytes) {
        UploadRequest request = new UploadRequest();
        request.setPurpose(UploadPurpose.GROUP_PHOTO);
        request.setTargetUid(GROUP_UID);
        request.setContentType(contentType);
        request.setSizeBytes(sizeBytes);
        return request;
    }

    private UploadRequest userPhotoRequest(String targetUid) {
        UploadRequest request = new UploadRequest();
        request.setPurpose(UploadPurpose.USER_PHOTO);
        request.setTargetUid(targetUid);
        request.setContentType("image/png");
        request.setSizeBytes(1024L);
        return request;
    }

    private Upload savedUpload() {
        ArgumentCaptor<Upload> captor = ArgumentCaptor.forClass(Upload.class);
        verify(uploadRepository).save(captor.capture());
        return captor.getValue();
    }

    // --- createUpload ---

    @Test
    void createUpload_newUpload_isPendingAndKeyedByItsOwnUid() {
        stubTargetAndSave();
        when(objectStorage.presignUpload(anyString(), anyString(), anyLong())).thenReturn("https://bucket/put");

        var response = uploadService.createUpload(request("image/png", 1024L), USER_ID);

        Upload upload = savedUpload();
        assertThat(upload.getStatus()).isEqualTo(UploadStatus.PENDING);
        assertThat(upload.getUid()).isEqualTo(response.getUid()).isNotBlank();
        // One opaque identifier, not two: the key is derived from the uid the API publishes.
        assertThat(upload.getStorageKey()).isEqualTo("group-photo/" + upload.getUid() + ".png");
        assertThat(upload.getGroupId()).isEqualTo(GROUP_ID);
        assertThat(upload.getUserId()).isEqualTo(USER_ID);
    }

    @Test
    void createUpload_userPhoto_recordsNoGroupAndItsOwnKeyPrefix() {
        when(userRepository.findByUidAndIsActiveTrue(USER_UID))
                .thenReturn(Optional.of(User.builder().idUser(USER_ID).uid(USER_UID).build()));
        when(uploadRepository.save(any(Upload.class))).thenAnswer(i -> i.getArgument(0));
        when(objectStorage.presignUpload(anyString(), anyString(), anyLong())).thenReturn("https://bucket/put");

        uploadService.createUpload(userPhotoRequest(USER_UID), USER_ID);

        Upload upload = savedUpload();
        // No group on the row: an avatar hangs on a person, which is what makes its read rule the
        // shared-household one rather than the group one.
        assertThat(upload.getGroupId()).isNull();
        assertThat(upload.getStorageKey()).isEqualTo("user-photo/" + upload.getUid() + ".png");
        verifyNoInteractions(groupRepository);
    }

    @Test
    void createUpload_userPhotoForAnUnknownUser_throwsNotFound() {
        when(userRepository.findByUidAndIsActiveTrue("ghost")).thenReturn(Optional.empty());

        // The target has to exist and be active before anything is signed for it, exactly as for a
        // group photo - a SUPER_ADMIN bypasses mayCreate, so this is the only check standing.
        assertThatThrownBy(() -> uploadService.createUpload(userPhotoRequest("ghost"), USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(uploadRepository);
    }

    @Test
    void createUpload_signsForTheExactTypeAndSizeRequested() {
        stubTargetAndSave();
        when(objectStorage.presignUpload(anyString(), anyString(), anyLong())).thenReturn("https://bucket/put");

        uploadService.createUpload(request("image/jpeg", 2048L), USER_ID);

        // Both are signed, so the bucket refuses anything else before the bytes reach us.
        String key = savedUpload().getStorageKey();
        verify(objectStorage).presignUpload(key, "image/jpeg", 2048L);
    }

    @Test
    void createUpload_jpeg_isStoredWithAJpgExtension() {
        stubTargetAndSave();
        when(objectStorage.presignUpload(anyString(), anyString(), anyLong())).thenReturn("https://bucket/put");

        uploadService.createUpload(request("image/jpeg", 10L), USER_ID);

        assertThat(savedUpload().getStorageKey()).endsWith(".jpg");
    }

    @Test
    void createUpload_webp_isStoredWithAWebpExtension() {
        stubTargetAndSave();
        when(objectStorage.presignUpload(anyString(), anyString(), anyLong())).thenReturn("https://bucket/put");

        uploadService.createUpload(request("image/webp", 10L), USER_ID);

        assertThat(savedUpload().getStorageKey()).endsWith(".webp");
    }

    @Test
    void createUpload_tellsTheCallerHowLongTheUrlLives() {
        stubTargetAndSave();
        when(objectStorage.presignUpload(anyString(), anyString(), anyLong())).thenReturn("https://bucket/put");

        var response = uploadService.createUpload(request("image/png", 10L), USER_ID);

        assertThat(response.getUploadUrl()).isEqualTo("https://bucket/put");
        assertThat(response.getExpiresInSeconds()).isEqualTo(300);
    }

    @Test
    void createUpload_unknownGroup_throwsNotFoundAndSignsNothing() {
        when(groupRepository.findByUidAndIsActiveTrue(GROUP_UID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> uploadService.createUpload(request("image/png", 10L), USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(uploadRepository, never()).save(any());
        verify(objectStorage, never()).presignUpload(anyString(), anyString(), anyLong());
    }

    // --- downloadUrl ---

    @Test
    void downloadUrl_knownUpload_signsItsStoredKey() {
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.of(
                Upload.builder().uid(UPLOAD_UID).storageKey("group-photo/x.png").build()));
        when(objectStorage.presignDownload("group-photo/x.png")).thenReturn("https://bucket/get");

        var response = uploadService.downloadUrl(UPLOAD_UID);

        assertThat(response.getUrl()).isEqualTo("https://bucket/get");
        assertThat(response.getExpiresInSeconds()).isEqualTo(900);
    }

    @Test
    void downloadUrl_sweptUpload_throwsNotFound() {
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.of(Upload.builder()
                .uid(UPLOAD_UID).storageKey("group-photo/x.png").status(UploadStatus.DELETED).build()));

        // The sweeper deletes the object before marking the row, so signing for it would hand out
        // a URL that only 404s at the bucket.
        assertThatThrownBy(() -> uploadService.downloadUrl(UPLOAD_UID))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(objectStorage, never()).presignDownload(anyString());
    }

    @Test
    void downloadUrl_unknownUid_throwsNotFound() {
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> uploadService.downloadUrl(UPLOAD_UID))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    // --- downloadUrls ---

    private static final AuthPrincipal CALLER =
            new AuthPrincipal(USER_ID, USER_UID, "user@example.com", UserRole.USER);

    private static Upload photoOf(String uid, Long groupId) {
        return Upload.builder().uid(uid).storageKey(uid + ".png")
                .status(UploadStatus.ATTACHED).purpose(UploadPurpose.GROUP_PHOTO)
                .userId(USER_ID).groupId(groupId)
                .build();
    }

    // The real audience rather than a stubbed verdict: what the narrowing does with it is the
    // thing under test, and UploadVisibilityTest owns how it is resolved.
    private void callerReaches(Long... groupIds) {
        when(uploadVisibility.audienceFor(anyCollection(), any()))
                .thenReturn(new UploadVisibility.Audience(USER_ID, false, Set.of(groupIds), Set.of()));
    }

    @Test
    void downloadUrls_signsOnlyTheImagesTheCallerMayRead() {
        when(uploadRepository.findByUidIn(any()))
                .thenReturn(List.of(photoOf("a", GROUP_ID), photoOf("b", 99L)));
        callerReaches(GROUP_ID);
        when(objectStorage.presignDownload("a.png")).thenReturn("https://bucket/a");

        var response = uploadService.downloadUrls(List.of("a", "b"), CALLER);

        // Left out rather than refused: unknown, swept and somebody else's all look alike, so a
        // batch cannot be turned into a list of which uids exist.
        assertThat(response.getUrls()).containsExactly(entry("a", "https://bucket/a"));
        assertThat(response.getExpiresInSeconds()).isEqualTo(900);
        verify(objectStorage, never()).presignDownload("b.png");
    }

    @Test
    void downloadUrls_sweptUpload_isLeftOutRatherThanFailingTheBatch() {
        Upload swept = photoOf("b", GROUP_ID);
        swept.setStatus(UploadStatus.DELETED);
        when(uploadRepository.findByUidIn(any()))
                .thenReturn(List.of(photoOf("a", GROUP_ID), swept));
        callerReaches(GROUP_ID);
        when(objectStorage.presignDownload("a.png")).thenReturn("https://bucket/a");

        // The object is already gone, so a URL for it would only 404 at the bucket.
        assertThat(uploadService.downloadUrls(List.of("a", "b"), CALLER).getUrls())
                .containsOnlyKeys("a");
    }

    @Test
    void downloadUrls_sameUidTwice_isLookedUpOnce() {
        when(uploadRepository.findByUidIn(any())).thenReturn(List.of(photoOf("a", GROUP_ID)));
        callerReaches(GROUP_ID);
        when(objectStorage.presignDownload("a.png")).thenReturn("https://bucket/a");

        uploadService.downloadUrls(List.of("a", "a", "a"), CALLER);

        verify(uploadRepository).findByUidIn(argThat(uids -> uids.size() == 1));
    }

    @Test
    void downloadUrls_nothingReadable_isAnEmptyAnswerRatherThanAnError() {
        when(uploadRepository.findByUidIn(any())).thenReturn(List.of());
        callerReaches();

        var response = uploadService.downloadUrls(List.of("a"), CALLER);

        assertThat(response.getUrls()).isEmpty();
        assertThat(response.getExpiresInSeconds()).isEqualTo(900);
        verify(objectStorage, never()).presignDownload(anyString());
    }

    // --- attachGroupPhoto ---

    private static final byte[] PNG_BYTES = {
            (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 13};

    private Group targetGroup(String currentPhotoUid) {
        return Group.builder().idGroup(GROUP_ID).uid(GROUP_UID).photoUid(currentPhotoUid).build();
    }

    private Upload groupPhoto(Long requesterId, UploadStatus status) {
        return Upload.builder()
                .uid(UPLOAD_UID)
                .storageKey(KEY)
                .purpose(UploadPurpose.GROUP_PHOTO)
                .contentType("image/png")
                .sizeBytes(12L)
                .status(status)
                .userId(requesterId)
                .groupId(GROUP_ID)
                .build();
    }

    private void stubPending(Long requesterId) {
        when(uploadRepository.findByUid(UPLOAD_UID))
                .thenReturn(Optional.of(groupPhoto(requesterId, UploadStatus.PENDING)));
    }

    private void stubObjectAsDeclared() {
        when(objectStorage.head(KEY)).thenReturn(Optional.of(new StoredObject("image/png", 12L)));
        when(objectStorage.readPrefix(KEY, 12)).thenReturn(Optional.of(PNG_BYTES));
    }

    @Test
    void attachGroupPhoto_ownPendingUploadThatArrived_isAttached() {
        Upload upload = groupPhoto(USER_ID, UploadStatus.PENDING);
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.of(upload));
        stubObjectAsDeclared();

        String stored = uploadService.attachGroupPhoto(UPLOAD_UID, targetGroup(null), USER_ID);

        assertThat(stored).isEqualTo(UPLOAD_UID);
        assertThat(upload.getStatus()).isEqualTo(UploadStatus.ATTACHED);
        assertThat(upload.getDateAttached()).isNotNull();
    }

    @Test
    void attachGroupPhoto_null_clearsThePhotoAndSupersedesTheOldOne() {
        Upload previous = groupPhoto(USER_ID, UploadStatus.ATTACHED);
        when(uploadRepository.findByUid("old-uid")).thenReturn(Optional.of(previous));

        String stored = uploadService.attachGroupPhoto(null, targetGroup("old-uid"), USER_ID);

        assertThat(stored).isNull();
        assertThat(previous.getStatus()).isEqualTo(UploadStatus.SUPERSEDED);
    }

    @Test
    void attachGroupPhoto_replacingAPhoto_supersedesTheOldOne() {
        Upload previous = groupPhoto(USER_ID, UploadStatus.ATTACHED);
        Upload replacement = groupPhoto(USER_ID, UploadStatus.PENDING);
        when(uploadRepository.findByUid("old-uid")).thenReturn(Optional.of(previous));
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.of(replacement));
        stubObjectAsDeclared();

        uploadService.attachGroupPhoto(UPLOAD_UID, targetGroup("old-uid"), USER_ID);

        // Nothing points at the replaced object any more, so the sweep may collect it.
        assertThat(previous.getStatus()).isEqualTo(UploadStatus.SUPERSEDED);
        assertThat(replacement.getStatus()).isEqualTo(UploadStatus.ATTACHED);
    }

    @Test
    void attachGroupPhoto_thePhotoTheGroupAlreadyHas_changesNothing() {
        // A repeated update must not fail just because the upload is no longer pending.
        String stored = uploadService.attachGroupPhoto(UPLOAD_UID, targetGroup(UPLOAD_UID), USER_ID);

        assertThat(stored).isEqualTo(UPLOAD_UID);
        verify(uploadRepository, never()).save(any());
        verify(objectStorage, never()).head(anyString());
    }

    @Test
    void attachGroupPhoto_unknownUid_throwsInvalidRequest() {
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> uploadService.attachGroupPhoto(UPLOAD_UID, targetGroup(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void attachGroupPhoto_someoneElsesUpload_throwsInvalidRequest() {
        stubPending(2L);

        assertThatThrownBy(() -> uploadService.attachGroupPhoto(UPLOAD_UID, targetGroup(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
        verify(objectStorage, never()).head(anyString());
    }

    @Test
    void attachGroupPhoto_uploadForAnotherGroup_throwsInvalidRequest() {
        Upload elsewhere = groupPhoto(USER_ID, UploadStatus.PENDING);
        elsewhere.setGroupId(99L);
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.of(elsewhere));

        assertThatThrownBy(() -> uploadService.attachGroupPhoto(UPLOAD_UID, targetGroup(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void attachGroupPhoto_anUploadAlreadySpent_throwsInvalidRequest() {
        when(uploadRepository.findByUid(UPLOAD_UID))
                .thenReturn(Optional.of(groupPhoto(USER_ID, UploadStatus.ATTACHED)));

        assertThatThrownBy(() -> uploadService.attachGroupPhoto(UPLOAD_UID, targetGroup(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void attachGroupPhoto_objectNeverArrived_throwsInvalidRequest() {
        stubPending(USER_ID);
        when(objectStorage.head(KEY)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> uploadService.attachGroupPhoto(UPLOAD_UID, targetGroup(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void attachGroupPhoto_objectIsADifferentSize_throwsInvalidRequest() {
        stubPending(USER_ID);
        when(objectStorage.head(KEY)).thenReturn(Optional.of(new StoredObject("image/png", 9999L)));

        assertThatThrownBy(() -> uploadService.attachGroupPhoto(UPLOAD_UID, targetGroup(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void attachGroupPhoto_objectIsADifferentType_throwsInvalidRequest() {
        stubPending(USER_ID);
        when(objectStorage.head(KEY)).thenReturn(Optional.of(new StoredObject("image/jpeg", 12L)));

        assertThatThrownBy(() -> uploadService.attachGroupPhoto(UPLOAD_UID, targetGroup(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void attachGroupPhoto_bytesAreNotTheDeclaredImage_throwsInvalidRequest() {
        // The header said PNG and the bucket stored that header; only the bytes give it away.
        stubPending(USER_ID);
        when(objectStorage.head(KEY)).thenReturn(Optional.of(new StoredObject("image/png", 12L)));
        when(objectStorage.readPrefix(KEY, 12)).thenReturn(Optional.of("<?php echo 1;".getBytes()));

        assertThatThrownBy(() -> uploadService.attachGroupPhoto(UPLOAD_UID, targetGroup(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
    }
    // --- attachUserPhoto ---

    private static final String USER_KEY = "user-photo/x.png";

    private User subject(String currentPhotoUid) {
        return User.builder().idUser(USER_ID).uid(USER_UID).photoUid(currentPhotoUid).build();
    }

    private Upload userPhoto(Long requesterId, UploadStatus status) {
        return Upload.builder()
                .uid(UPLOAD_UID)
                .storageKey(USER_KEY)
                .purpose(UploadPurpose.USER_PHOTO)
                .contentType("image/png")
                .sizeBytes(12L)
                .status(status)
                .userId(requesterId)
                .build();
    }

    private void stubUserObjectAsDeclared() {
        when(objectStorage.head(USER_KEY)).thenReturn(Optional.of(new StoredObject("image/png", 12L)));
        when(objectStorage.readPrefix(USER_KEY, 12)).thenReturn(Optional.of(PNG_BYTES));
    }

    @Test
    void attachUserPhoto_ownPendingUploadThatArrived_isAttached() {
        Upload upload = userPhoto(USER_ID, UploadStatus.PENDING);
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.of(upload));
        stubUserObjectAsDeclared();

        String stored = uploadService.attachUserPhoto(UPLOAD_UID, subject(null), USER_ID);

        assertThat(stored).isEqualTo(UPLOAD_UID);
        assertThat(upload.getStatus()).isEqualTo(UploadStatus.ATTACHED);
        assertThat(upload.getDateAttached()).isNotNull();
    }

    @Test
    void attachUserPhoto_null_clearsThePhotoAndSupersedesTheOldOne() {
        Upload previous = userPhoto(USER_ID, UploadStatus.ATTACHED);
        when(uploadRepository.findByUid("old-uid")).thenReturn(Optional.of(previous));

        String stored = uploadService.attachUserPhoto(null, subject("old-uid"), USER_ID);

        // Clearing ours is what lets the Google picture show again.
        assertThat(stored).isNull();
        assertThat(previous.getStatus()).isEqualTo(UploadStatus.SUPERSEDED);
    }

    @Test
    void attachUserPhoto_replacingAPhoto_supersedesTheOldOne() {
        Upload previous = userPhoto(USER_ID, UploadStatus.ATTACHED);
        Upload replacement = userPhoto(USER_ID, UploadStatus.PENDING);
        when(uploadRepository.findByUid("old-uid")).thenReturn(Optional.of(previous));
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.of(replacement));
        stubUserObjectAsDeclared();

        uploadService.attachUserPhoto(UPLOAD_UID, subject("old-uid"), USER_ID);

        assertThat(previous.getStatus()).isEqualTo(UploadStatus.SUPERSEDED);
        assertThat(replacement.getStatus()).isEqualTo(UploadStatus.ATTACHED);
    }

    @Test
    void attachUserPhoto_thePhotoTheAccountAlreadyHas_changesNothing() {
        String stored = uploadService.attachUserPhoto(UPLOAD_UID, subject(UPLOAD_UID), USER_ID);

        assertThat(stored).isEqualTo(UPLOAD_UID);
        verify(uploadRepository, never()).save(any());
        verify(objectStorage, never()).head(anyString());
    }

    @Test
    void attachUserPhoto_unknownUid_throwsInvalidRequest() {
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> uploadService.attachUserPhoto(UPLOAD_UID, subject(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void attachUserPhoto_someoneElsesUpload_throwsInvalidRequest() {
        when(uploadRepository.findByUid(UPLOAD_UID))
                .thenReturn(Optional.of(userPhoto(2L, UploadStatus.PENDING)));

        assertThatThrownBy(() -> uploadService.attachUserPhoto(UPLOAD_UID, subject(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
        verify(objectStorage, never()).head(anyString());
    }

    @Test
    void attachUserPhoto_aGroupPhotoOfferedAsAnAvatar_throwsInvalidRequest() {
        // An upload is usable only for what it was signed for: the purpose is what decided who may
        // read the object, so letting one stand in for another would move its audience after the fact.
        when(uploadRepository.findByUid(UPLOAD_UID))
                .thenReturn(Optional.of(groupPhoto(USER_ID, UploadStatus.PENDING)));

        assertThatThrownBy(() -> uploadService.attachUserPhoto(UPLOAD_UID, subject(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
        verify(objectStorage, never()).head(anyString());
    }

    @Test
    void attachUserPhoto_ontoSomebodyElsesAccount_throwsInvalidRequest() {
        // The caller signed it for themselves, so it cannot land on another profile even if the
        // service were reached with one - belt to the 403 UserService answers first.
        when(uploadRepository.findByUid(UPLOAD_UID))
                .thenReturn(Optional.of(userPhoto(USER_ID, UploadStatus.PENDING)));
        User somebodyElse = User.builder().idUser(2L).uid("other-user").build();

        assertThatThrownBy(() -> uploadService.attachUserPhoto(UPLOAD_UID, somebodyElse, USER_ID))
                .isInstanceOf(InvalidRequestException.class);
        verify(objectStorage, never()).head(anyString());
    }

    @Test
    void attachUserPhoto_anUploadAlreadySpent_throwsInvalidRequest() {
        when(uploadRepository.findByUid(UPLOAD_UID))
                .thenReturn(Optional.of(userPhoto(USER_ID, UploadStatus.ATTACHED)));

        assertThatThrownBy(() -> uploadService.attachUserPhoto(UPLOAD_UID, subject(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
        verify(objectStorage, never()).head(anyString());
    }

    @Test
    void attachUserPhoto_bytesAreNotTheDeclaredImage_throwsInvalidRequest() {
        // Proves this path runs the same declaration check the group photo does.
        when(uploadRepository.findByUid(UPLOAD_UID))
                .thenReturn(Optional.of(userPhoto(USER_ID, UploadStatus.PENDING)));
        when(objectStorage.head(USER_KEY)).thenReturn(Optional.of(new StoredObject("image/png", 12L)));
        when(objectStorage.readPrefix(USER_KEY, 12)).thenReturn(Optional.of("<?php echo 1;".getBytes()));

        assertThatThrownBy(() -> uploadService.attachUserPhoto(UPLOAD_UID, subject(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void releaseUserPhoto_supersedesTheCurrentPhoto() {
        Upload current = userPhoto(USER_ID, UploadStatus.ATTACHED);
        when(uploadRepository.findByUid("old-uid")).thenReturn(Optional.of(current));

        uploadService.releaseUserPhoto(subject("old-uid"));

        // A deactivated account's face stops being stored: the sweep collects the object.
        assertThat(current.getStatus()).isEqualTo(UploadStatus.SUPERSEDED);
    }
    // --- task and completion photos ---

    private static final Long TASK_ID = 44L;
    private static final String TASK_UID = "tsk-1";

    private Task targetTask(String currentPhotoUid) {
        return Task.builder().idTask(TASK_ID).uid(TASK_UID).photoUid(currentPhotoUid)
                .group(Group.builder().idGroup(GROUP_ID).uid(GROUP_UID).build())
                .build();
    }

    private Upload photoFor(UploadPurpose purpose, Long groupId, Long taskId, UploadStatus status) {
        return Upload.builder()
                .uid(UPLOAD_UID).storageKey(KEY).purpose(purpose)
                .contentType("image/png").sizeBytes(12L).status(status)
                .userId(USER_ID)
                .groupId(groupId).taskId(taskId)
                .build();
    }

    @Test
    void attachTaskPhoto_ownPendingUploadForThatHousehold_isAttached() {
        Upload upload = photoFor(UploadPurpose.TASK_PHOTO, GROUP_ID, null,
                UploadStatus.PENDING);
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.of(upload));
        stubObjectAsDeclared();

        String stored = uploadService.attachTaskPhoto(UPLOAD_UID, targetTask(null), USER_ID);

        assertThat(stored).isEqualTo(UPLOAD_UID);
        assertThat(upload.getStatus()).isEqualTo(UploadStatus.ATTACHED);
    }

    @Test
    void attachTaskPhoto_uploadSignedForAnotherHousehold_throwsInvalidRequest() {
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.of(
                photoFor(UploadPurpose.TASK_PHOTO, 999L, null, UploadStatus.PENDING)));

        // The household is what a task photo is signed against, so it is what has to match - a
        // picture signed for one home must not land on another home's chore.
        assertThatThrownBy(() -> uploadService.attachTaskPhoto(UPLOAD_UID, targetTask(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void attachTaskPhoto_aCompletionPhotoOfferedAsAReferencePicture_throwsInvalidRequest() {
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.of(
                photoFor(UploadPurpose.COMPLETION_PHOTO, GROUP_ID, TASK_ID, UploadStatus.PENDING)));

        // Purpose is part of what was signed: proof of one round is not the chore's own picture.
        assertThatThrownBy(() -> uploadService.attachTaskPhoto(UPLOAD_UID, targetTask(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void attachTaskPhoto_null_clearsThePhotoAndSupersedesTheOldOne() {
        Upload previous = photoFor(UploadPurpose.TASK_PHOTO, GROUP_ID, null,
                UploadStatus.ATTACHED);
        when(uploadRepository.findByUid("old-uid")).thenReturn(Optional.of(previous));

        assertThat(uploadService.attachTaskPhoto(null, targetTask("old-uid"), USER_ID)).isNull();
        assertThat(previous.getStatus()).isEqualTo(UploadStatus.SUPERSEDED);
    }

    @Test
    void attachCompletionPhoto_ownPendingUploadSignedForThatTask_isAttached() {
        Upload upload = photoFor(UploadPurpose.COMPLETION_PHOTO, GROUP_ID, TASK_ID,
                UploadStatus.PENDING);
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.of(upload));
        stubObjectAsDeclared();

        String stored = uploadService.attachCompletionPhoto(UPLOAD_UID, targetTask(null), USER_ID);

        assertThat(stored).isEqualTo(UPLOAD_UID);
        assertThat(upload.getStatus()).isEqualTo(UploadStatus.ATTACHED);
    }

    @Test
    void attachCompletionPhoto_uploadSignedForAnotherTask_throwsInvalidRequest() {
        // Signed for a different chore in the same household: the household agreeing is not
        // enough, the chore itself has to.
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.of(
                photoFor(UploadPurpose.COMPLETION_PHOTO, GROUP_ID, 999L, UploadStatus.PENDING)));

        // The task is the target here, not the household: proof taken for one chore must not be
        // offered as proof of another, even inside the same home.
        assertThatThrownBy(() ->
                uploadService.attachCompletionPhoto(UPLOAD_UID, targetTask(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void attachCompletionPhoto_somebodyElsesUpload_throwsInvalidRequest() {
        Upload theirs = photoFor(UploadPurpose.COMPLETION_PHOTO, GROUP_ID, TASK_ID,
                UploadStatus.PENDING);
        theirs.setUserId(999L);
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.of(theirs));

        assertThatThrownBy(() ->
                uploadService.attachCompletionPhoto(UPLOAD_UID, targetTask(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void attachCompletionPhoto_bytesAreNotTheDeclaredImage_throwsInvalidRequest() {
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.of(
                photoFor(UploadPurpose.COMPLETION_PHOTO, GROUP_ID, TASK_ID, UploadStatus.PENDING)));
        when(objectStorage.head(KEY)).thenReturn(Optional.of(new StoredObject("image/png", 12L)));
        when(objectStorage.readPrefix(KEY, 12)).thenReturn(Optional.of(new byte[12]));

        // The bucket stores whatever content type it is handed, so the magic number is the real
        // check - the same guard every other purpose gets.
        assertThatThrownBy(() ->
                uploadService.attachCompletionPhoto(UPLOAD_UID, targetTask(null), USER_ID))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    void attachCompletionPhoto_noPhotoSent_isNullAndReadsNothing() {
        assertThat(uploadService.attachCompletionPhoto(null, targetTask(null), USER_ID)).isNull();
        verifyNoInteractions(objectStorage);
    }

    @Test
    void releaseCompletionPhoto_always_supersedesTheProof() {
        Upload proof = photoFor(UploadPurpose.COMPLETION_PHOTO, GROUP_ID, TASK_ID,
                UploadStatus.ATTACHED);
        when(uploadRepository.findByUid(UPLOAD_UID)).thenReturn(Optional.of(proof));

        uploadService.releaseCompletionPhoto(UPLOAD_UID);

        assertThat(proof.getStatus()).isEqualTo(UploadStatus.SUPERSEDED);
    }

    @Test
    void createUpload_completionPhoto_recordsBothTheChoreAndItsHousehold() {
        when(taskRepository.findByUidAndIsActiveTrue(TASK_UID))
                .thenReturn(Optional.of(targetTask(null)));
        when(uploadRepository.save(any(Upload.class))).thenAnswer(i -> i.getArgument(0));

        uploadService.createUpload(
                uploadRequest(UploadPurpose.COMPLETION_PHOTO, TASK_UID), USER_ID);

        ArgumentCaptor<Upload> saved = ArgumentCaptor.forClass(Upload.class);
        verify(uploadRepository).save(saved.capture());
        // The chore is what an attach must match; the household is what the read rule asks
        // about, so a completion photo has to carry it like every other purpose does.
        assertThat(saved.getValue().getTaskId()).isEqualTo(TASK_ID);
        assertThat(saved.getValue().getGroupId()).isEqualTo(GROUP_ID);
        assertThat(saved.getValue().getStorageKey()).startsWith("completion-photo/");
    }

    @Test
    void createUpload_completionPhotoForAnUnknownTask_throwsNotFoundAndSignsNothing() {
        when(taskRepository.findByUidAndIsActiveTrue("gone")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> uploadService.createUpload(
                uploadRequest(UploadPurpose.COMPLETION_PHOTO, "gone"), USER_ID))
                .isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(objectStorage);
    }

    private static UploadRequest uploadRequest(UploadPurpose purpose, String targetUid) {
        UploadRequest request = new UploadRequest();
        request.setPurpose(purpose);
        request.setTargetUid(targetUid);
        request.setContentType("image/png");
        request.setSizeBytes(12L);
        return request;
    }
}
