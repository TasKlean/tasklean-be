package com.tasklean.api.domain.upload;

import com.tasklean.api.auth.jwt.AuthPrincipal;
import com.tasklean.api.common.ErrorCodes;
import com.tasklean.api.common.ErrorMessages;
import com.tasklean.api.common.exception.InvalidRequestException;
import com.tasklean.api.common.exception.ResourceNotFoundException;
import com.tasklean.api.common.storage.ObjectStorage;
import com.tasklean.api.common.storage.StoredObject;
import com.tasklean.api.config.StorageProperties;
import com.tasklean.api.domain.group.Group;
import com.tasklean.api.domain.group.GroupRepository;
import com.tasklean.api.domain.task.Task;
import com.tasklean.api.domain.task.TaskRepository;
import com.tasklean.api.domain.upload.dto.SignedUrlResponse;
import com.tasklean.api.domain.upload.dto.SignedUrlsResponse;
import com.tasklean.api.domain.upload.dto.UploadRequest;
import com.tasklean.api.domain.upload.dto.UploadResponse;
import com.tasklean.api.domain.user.User;
import com.tasklean.api.domain.user.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Hands out signed URLs for uploaded images, and keeps the record of what was signed for. Image
 * bytes never reach this process: the browser PUTs them to the bucket and reads them back from it.
 *
 * <p>A signed URL is a credential, so one is never logged — only the uid it belongs to.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UploadService {

    private final UploadRepository uploadRepository;
    private final GroupRepository groupRepository;
    private final UserRepository userRepository;
    private final TaskRepository taskRepository;
    private final UploadVisibility uploadVisibility;
    private final ObjectStorage objectStorage;
    private final StorageProperties storageProperties;
    private final Clock clock;

    /**
     * Records an intended upload and signs the URL it may be written to. The type and size are part
     * of the signature, so the bucket refuses bytes that differ from what was asked for.
     *
     * @param request      what the image is for, its type and its exact size
     * @param callerUserId the id of the authenticated caller
     * @return the upload's uid and the URL to PUT to
     * @throws ResourceNotFoundException if the target does not exist or has been deleted
     */
    @Transactional
    public UploadResponse createUpload(UploadRequest request, Long callerUserId) {
        UploadTarget target = requireTarget(request);

        String uid = UUID.randomUUID().toString();
        // The key is derived from the uid, so there is one opaque identifier rather than two.
        String storageKey = request.getPurpose().keyPrefix() + "/" + uid + extension(request.getContentType());

        Upload upload = uploadRepository.save(Upload.builder()
                .uid(uid)
                .storageKey(storageKey)
                .purpose(request.getPurpose())
                .contentType(request.getContentType())
                .sizeBytes(request.getSizeBytes())
                .status(UploadStatus.PENDING)
                .userId(callerUserId)
                .groupId(target.groupId())
                .taskId(target.taskId())
                .build());

        // The target rather than the group: a user photo has no group, and the uid is what the
        // caller named anyway.
        log.info("Upload signed: uid={} purpose={} target={} bytes={}",
                upload.getUid(), upload.getPurpose(), request.getTargetUid(), upload.getSizeBytes());

        return UploadResponse.builder()
                .uid(upload.getUid())
                .uploadUrl(objectStorage.presignUpload(
                        storageKey, request.getContentType(), request.getSizeBytes()))
                .expiresInSeconds(storageProperties.getUploadTtl().toSeconds())
                .build();
    }

    /**
     * Signs a short-lived URL the upload's image can be read from.
     *
     * @param uid the upload's public uid
     * @return the URL and how long it stays valid
     * @throws ResourceNotFoundException if no upload has that uid
     */
    public SignedUrlResponse downloadUrl(String uid) {
        Upload upload = uploadRepository.findByUid(uid)
                // The sweeper deletes the object before marking the row, so a DELETED upload has
                // nothing behind it: signing for it would hand out a URL that only 404s.
                .filter(u -> u.getStatus() != UploadStatus.DELETED)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.UPLOAD_NOT_FOUND));
        return SignedUrlResponse.builder()
                .url(objectStorage.presignDownload(upload.getStorageKey()))
                .expiresInSeconds(storageProperties.getDownloadTtl().toSeconds())
                .build();
    }

    /**
     * Signs a read URL for each of several images at once, so one screen's worth of pictures is
     * one call rather than one call per picture.
     *
     * <p>A uid the caller may not read is left out rather than refused, and so is one that is
     * unknown or already swept: all three look alike, so a batch cannot be turned into a list of
     * which uids exist. The authorization is row-level, which is why it narrows here rather than
     * gating the endpoint.
     *
     * @param uids   the uploads' public uids, repeats and all
     * @param caller the authenticated caller
     * @return a URL per uid that could be signed, and how long they stay valid
     */
    public SignedUrlsResponse downloadUrls(Collection<String> uids, AuthPrincipal caller) {
        Set<String> wanted = new LinkedHashSet<>(uids);
        // The sweeper deletes the object before marking the row, so a DELETED upload has nothing
        // behind it - the same reason the single read refuses one.
        List<Upload> found = uploadRepository.findByUidIn(wanted).stream()
                .filter(upload -> upload.getStatus() != UploadStatus.DELETED)
                .toList();
        UploadVisibility.Audience audience = uploadVisibility.audienceFor(found, caller);

        Map<String, String> urls = new LinkedHashMap<>();
        for (Upload upload : found) {
            if (audience.allows(upload)) {
                urls.put(upload.getUid(), objectStorage.presignDownload(upload.getStorageKey()));
            }
        }

        // Counts alone: a signed URL is a credential, and a hundred uids is noise on every line.
        log.info("Upload urls signed: asked={} signed={}", wanted.size(), urls.size());
        return SignedUrlsResponse.builder()
                .urls(urls)
                .expiresInSeconds(storageProperties.getDownloadTtl().toSeconds())
                .build();
    }

    /**
     * Points a group at an uploaded photo, after proving the object is really there and is really
     * what was declared. The bucket cannot be trusted to have refused a mismatch — a local one does
     * not even try — so the checks happen here, before anything stored points at the object.
     *
     * <p>Re-sending the photo a group already has is a no-op, so a repeated update is harmless.
     *
     * @param uploadUid    the upload's public uid, or {@code null} to clear the photo
     * @param group        the group the photo belongs to
     * @param callerUserId the id of the authenticated caller
     * @return the uid to store on the group, or {@code null} when the photo is being cleared
     * @throws InvalidRequestException if the upload is not this caller's pending group photo for
     *                                 this group, or its object does not match what was declared
     */
    @Transactional
    public String attachGroupPhoto(String uploadUid, Group group, Long callerUserId) {
        if (uploadUid == null) {
            supersede(group.getPhotoUid(), null);
            return null;
        }
        if (uploadUid.equals(group.getPhotoUid())) {
            return uploadUid;
        }

        Upload upload = uploadRepository.findByUid(uploadUid)
                .orElseThrow(this::unusable);
        requireOwnPendingGroupPhoto(upload, group, callerUserId);
        requireObjectMatchesDeclaration(upload);

        supersede(group.getPhotoUid(), uploadUid);
        upload.setStatus(UploadStatus.ATTACHED);
        upload.setDateAttached(LocalDateTime.now(clock));
        uploadRepository.save(upload);
        log.info("Upload attached: uid={} purpose={} groupUid={}",
                upload.getUid(), upload.getPurpose(), group.getUid());
        return upload.getUid();
    }

    // Everything the caller claimed about the upload, checked against the row we wrote at signing.
    private void requireOwnPendingGroupPhoto(Upload upload, Group group, Long callerUserId) {
        boolean ownPendingPhotoForThisGroup = upload.getStatus() == UploadStatus.PENDING
                && upload.getPurpose() == UploadPurpose.GROUP_PHOTO
                && callerUserId.equals(upload.getUserId())
                && upload.getGroupId() != null
                && upload.getGroupId().equals(group.getIdGroup());
        if (!ownPendingPhotoForThisGroup) {
            throw unusable();
        }
    }

    // The object has to exist and be what was signed for, bytes included: a content type is the
    // uploader's assertion until the magic number agrees with it.
    private void requireObjectMatchesDeclaration(Upload upload) {
        StoredObject stored = objectStorage.head(upload.getStorageKey()).orElseThrow(this::unusable);
        if (stored.contentLength() != upload.getSizeBytes()
                || !upload.getContentType().equals(stored.contentType())) {
            throw unusable();
        }
        byte[] prefix = objectStorage.readPrefix(upload.getStorageKey(), ImageSignature.BYTES_NEEDED)
                .orElseThrow(this::unusable);
        if (!ImageSignature.matches(upload.getContentType(), prefix)) {
            throw unusable();
        }
    }

    /**
     * Releases a group's photo, for when the group itself is being deleted. The row is marked
     * superseded so the sweep collects the object; left attached, nothing would ever collect it.
     *
     * @param group the group being deleted
     */
    @Transactional
    public void releaseGroupPhoto(Group group) {
        supersede(group.getPhotoUid(), null);
    }

    /**
     * Points a task at its reference photo, after the same proof the other photos need.
     *
     * <p>Re-sending the photo the task already has is a no-op.
     *
     * @param uploadUid    the upload's public uid, or {@code null} to clear the photo
     * @param task         the task the photo belongs to
     * @param callerUserId the id of the authenticated caller
     * @return the uid to store on the task, or {@code null} when the photo is being cleared
     * @throws InvalidRequestException if the upload is not this caller's pending task photo for this
     *                                 task's household, or its object does not match what was declared
     */
    @Transactional
    public String attachTaskPhoto(String uploadUid, Task task, Long callerUserId) {
        if (uploadUid == null) {
            supersede(task.getPhotoUid(), null);
            return null;
        }
        if (uploadUid.equals(task.getPhotoUid())) {
            return uploadUid;
        }

        Upload upload = uploadRepository.findByUid(uploadUid).orElseThrow(this::unusable);
        // Checked against the household, not the task: the photo is signed on the create form, when
        // the task it will belong to does not exist yet.
        requireOwnPending(upload, UploadPurpose.TASK_PHOTO, callerUserId,
                upload.getGroupId() != null
                        && upload.getGroupId().equals(task.getGroup().getIdGroup()));
        requireObjectMatchesDeclaration(upload);

        supersede(task.getPhotoUid(), uploadUid);
        markAttached(upload);
        log.info("Upload attached: uid={} purpose={} taskUid={}",
                upload.getUid(), upload.getPurpose(), task.getUid());
        return upload.getUid();
    }

    /**
     * Releases a task's reference photo, so the sweeper collects the object.
     *
     * @param task the task whose photo is no longer reachable
     */
    @Transactional
    public void releaseTaskPhoto(Task task) {
        supersede(task.getPhotoUid(), null);
    }

    /**
     * Points one round of a chore at the photo proving it was done.
     *
     * @param uploadUid    the upload's public uid, or {@code null} when no proof was sent
     * @param task         the task the round belongs to
     * @param callerUserId the id of the authenticated caller
     * @return the uid to store on the instance, or {@code null} when none was sent
     * @throws InvalidRequestException if the upload is not this caller's pending completion photo
     *                                 signed for this task, or its object does not match what was
     *                                 declared
     */
    @Transactional
    public String attachCompletionPhoto(String uploadUid, Task task, Long callerUserId) {
        if (uploadUid == null) {
            return null;
        }

        Upload upload = uploadRepository.findByUid(uploadUid).orElseThrow(this::unusable);
        // Checked against the task itself. This one is signed against a chore that already exists,
        // so proof taken for one round must not be attachable to another chore's.
        requireOwnPending(upload, UploadPurpose.COMPLETION_PHOTO, callerUserId,
                upload.getTaskId() != null
                        && upload.getTaskId().equals(task.getIdTask()));
        requireObjectMatchesDeclaration(upload);

        markAttached(upload);
        log.info("Upload attached: uid={} purpose={} taskUid={}",
                upload.getUid(), upload.getPurpose(), task.getUid());
        return upload.getUid();
    }

    /**
     * Releases the photo behind an undone round, so the sweeper collects the object.
     *
     * @param photoUid the instance's photo uid, or {@code null} if it had none
     */
    @Transactional
    public void releaseCompletionPhoto(String photoUid) {
        supersede(photoUid, null);
    }

    // Everything the caller claimed, checked against the row written at signing. The target test
    // differs per purpose and is passed in; the rest is the same every time.
    private void requireOwnPending(Upload upload, UploadPurpose purpose, Long callerUserId,
                                   boolean targetMatches) {
        boolean usable = upload.getStatus() == UploadStatus.PENDING
                && upload.getPurpose() == purpose
                && callerUserId.equals(upload.getUserId())
                && targetMatches;
        if (!usable) {
            throw unusable();
        }
    }

    private void markAttached(Upload upload) {
        upload.setStatus(UploadStatus.ATTACHED);
        upload.setDateAttached(LocalDateTime.now(clock));
        uploadRepository.save(upload);
    }

    /**
     * Points a user at an uploaded photo, after the same proof a group photo needs: that the object
     * is really there and is really what was declared.
     *
     * <p>Re-sending the photo the account already has is a no-op.
     *
     * @param uploadUid    the upload's public uid, or {@code null} to clear the photo
     * @param user         the account the photo belongs to
     * @param callerUserId the id of the authenticated caller
     * @return the uid to store on the user, or {@code null} when the photo is being cleared
     * @throws InvalidRequestException if the upload is not this caller's own pending user photo, or
     *                                 its object does not match what was declared
     */
    @Transactional
    public String attachUserPhoto(String uploadUid, User user, Long callerUserId) {
        if (uploadUid == null) {
            supersede(user.getPhotoUid(), null);
            return null;
        }
        if (uploadUid.equals(user.getPhotoUid())) {
            return uploadUid;
        }

        Upload upload = uploadRepository.findByUid(uploadUid)
                .orElseThrow(this::unusable);
        requireOwnPendingUserPhoto(upload, user, callerUserId);
        requireObjectMatchesDeclaration(upload);

        supersede(user.getPhotoUid(), uploadUid);
        upload.setStatus(UploadStatus.ATTACHED);
        upload.setDateAttached(LocalDateTime.now(clock));
        uploadRepository.save(upload);
        log.info("Upload attached: uid={} purpose={} userUid={}",
                upload.getUid(), upload.getPurpose(), user.getUid());
        return upload.getUid();
    }

    /**
     * Releases a user's photo, for when the account is being deactivated or deleted. Marking the
     * row superseded is what hands the object to the sweep; left attached, nothing collects it.
     *
     * @param user the account being deactivated or deleted
     */
    @Transactional
    public void releaseUserPhoto(User user) {
        supersede(user.getPhotoUid(), null);
    }

    // A user photo carries no group, so its uploader is the only link back to a person - which is
    // enough, because mayCreate already forced the uploader to be the subject.
    private void requireOwnPendingUserPhoto(Upload upload, User user, Long callerUserId) {
        boolean ownPendingPhotoForThisAccount = upload.getStatus() == UploadStatus.PENDING
                && upload.getPurpose() == UploadPurpose.USER_PHOTO
                && callerUserId.equals(upload.getUserId())
                && callerUserId.equals(user.getIdUser());
        if (!ownPendingPhotoForThisAccount) {
            throw unusable();
        }
    }

    // A replaced photo's object is nobody's any more, so the sweep collects it. Takes the uid
    // rather than what holds it, so a group and a user share the one implementation.
    private void supersede(String currentUid, String replacementUid) {
        Optional.ofNullable(currentUid)
                .filter(current -> !current.equals(replacementUid))
                .flatMap(uploadRepository::findByUid)
                .ifPresent(previous -> {
                    previous.setStatus(UploadStatus.SUPERSEDED);
                    uploadRepository.save(previous);
                });
    }

    // One failure for every way an attach can be refused: which check caught it is our business.
    private InvalidRequestException unusable() {
        return new InvalidRequestException(ErrorMessages.UPLOAD_NOT_USABLE, ErrorCodes.UPLOAD_NOT_USABLE);
    }

    // The target is a different entity per purpose and must exist before anything is signed for
    // it. The household is what scopes who may read the image later, so every purpose that has one
    // records it - including a completion photo, which resolves it through the chore.
    private UploadTarget requireTarget(UploadRequest request) {
        return switch (request.getPurpose()) {
            case GROUP_PHOTO, TASK_PHOTO ->
                    new UploadTarget(requireGroup(request.getTargetUid()).getIdGroup(), null);
            // Both: the chore is what an attach must match, and its household is what the read
            // rule asks about - the same question every other purpose answers.
            case COMPLETION_PHOTO -> {
                Task task = requireTask(request.getTargetUid());
                yield new UploadTarget(task.getGroup().getIdGroup(), task.getIdTask());
            }
            case USER_PHOTO -> {
                requireUser(request.getTargetUid());
                yield new UploadTarget(null, null);
            }
        };
    }

    // What a signed upload is recorded against, as ids: no foreign key backs these, so there is no
    // association to hold. Neither side is set for a photo whose owner is the caller themselves.
    private record UploadTarget(Long groupId, Long taskId) {
    }

    private Task requireTask(String taskUid) {
        return taskRepository.findByUidAndIsActiveTrue(taskUid)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.TASK_NOT_FOUND));
    }

    private void requireUser(String userUid) {
        userRepository.findByUidAndIsActiveTrue(userUid)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.USER_NOT_FOUND));
    }

    private Group requireGroup(String groupUid) {
        return groupRepository.findByUidAndIsActiveTrue(groupUid)
                .orElseThrow(() -> new ResourceNotFoundException(ErrorMessages.GROUP_NOT_FOUND));
    }

    // The type is already narrowed to the allowlist by validation, so this cannot fall through.
    private String extension(String contentType) {
        return switch (contentType) {
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            default -> ".webp";
        };
    }
}
