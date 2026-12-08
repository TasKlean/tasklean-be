package com.tasklean.api.domain.upload;

import com.tasklean.api.auth.jwt.AuthPrincipal;
import com.tasklean.api.domain.groupmember.GroupMemberRepository;
import com.tasklean.api.domain.user.UserRole;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Decides which uploaded images a caller may read. An image is never its own authorization
 * boundary - the thing it hangs on is - and that rule is row-level, so it narrows a batch here
 * rather than answering yes or no to an endpoint the way a {@code @PreAuthorize} does.
 *
 * <p>The one definition of the rule, for the single read and the batch alike. The audience is
 * resolved once per batch, so one image and a hundred cost the same two queries.
 */
@Component
@RequiredArgsConstructor
public class UploadVisibility {

    private final GroupMemberRepository groupMemberRepository;

    /**
     * Resolves what the caller may reach across one batch of images.
     *
     * @param uploads the images being asked about; only their purposes and targets are read
     * @param caller  the authenticated caller, or {@code null} for none
     * @return the audience each image is then tested against
     */
    public Audience audienceFor(Collection<Upload> uploads, AuthPrincipal caller) {
        if (caller == null) {
            return new Audience(null, false, Set.of(), Set.of());
        }
        // Any platform role above USER reads across households - the same span the single read's
        // own hasRole('ADMIN') already admits through the role hierarchy.
        if (caller.role() != UserRole.USER) {
            return new Audience(caller.userId(), true, Set.of(), Set.of());
        }
        Set<Long> groupIds = Set.copyOf(groupMemberRepository.findActiveGroupIds(caller.userId()));
        return new Audience(caller.userId(), false, groupIds,
                sharedUploaders(uploads, groupIds, caller.userId()));
    }

    /**
     * Whether the caller may read one image.
     *
     * @param upload the image, or {@code null} for none
     * @param caller the authenticated caller, or {@code null} for none
     * @return {@code true} if it is theirs to see
     */
    public boolean mayRead(Upload upload, AuthPrincipal caller) {
        return upload != null && audienceFor(List.of(upload), caller).allows(upload);
    }

    /**
     * Whether an image may be signed into a read that was already authorized for one household.
     * The caller's membership is not re-checked - the read that is answering proved it - so this
     * only asserts the image really does hang on that household, and nothing else.
     *
     * <p>Matching the household rather than trusting the pointer is what makes it fail closed: an
     * image attached somewhere else, or still pending, or already swept, is simply not signed.
     *
     * @param upload  the image, or {@code null} for none
     * @param groupId the household the read was authorized for
     * @return {@code true} if the image belongs to that household and has an object behind it
     */
    public boolean attachedToGroup(Upload upload, Long groupId) {
        return upload != null
                && upload.getStatus() == UploadStatus.ATTACHED
                && groupId != null
                && groupId.equals(upload.getGroupId());
    }

    // An avatar hangs on a person rather than on a household, so its audience is whoever shares a
    // group with the uploader - asked once for the batch, and only when one is in it.
    private Set<Long> sharedUploaders(Collection<Upload> uploads, Set<Long> groupIds, Long callerUserId) {
        Set<Long> uploaders = uploads.stream()
                .filter(upload -> upload.getPurpose() == UploadPurpose.USER_PHOTO)
                .map(Upload::getUserId)
                .filter(Objects::nonNull)
                // Not the caller: their own avatar is answered by being its requester, so asking
                // whether they share a household with themselves is a query for nothing.
                .filter(userId -> !userId.equals(callerUserId))
                .collect(Collectors.toSet());
        // Never run empty: Postgres refuses an `in ()` outright, so an absent side is answered here.
        if (uploaders.isEmpty() || groupIds.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(groupMemberRepository.findActiveMembersOfGroups(uploaders, groupIds));
    }

    /**
     * One caller's reach over one batch of images: the households they belong to, and the people
     * whose avatars they share one with. Holds no image, so it answers for any of them.
     *
     * @param callerUserId      the caller's internal id, or {@code null} for an unauthenticated one
     * @param readsEverything   whether a platform role puts every household in reach
     * @param groupIds          the households the caller is an active member of
     * @param sharedUploaderIds the uploaders who share one of those households
     */
    public record Audience(Long callerUserId, boolean readsEverything, Set<Long> groupIds,
                           Set<Long> sharedUploaderIds) {

        /**
         * Whether the caller may read this image.
         *
         * @param upload the image, or {@code null} for none
         * @return {@code true} if it is theirs to see
         */
        public boolean allows(Upload upload) {
            if (upload == null) {
                return false;
            }
            if (readsEverything) {
                return true;
            }
            // Signed for and attached to nothing yet, so it hangs on nothing: visible to whoever
            // asked for it and to nobody else.
            if (upload.getStatus() == UploadStatus.PENDING) {
                return isRequester(upload);
            }
            return switch (upload.getPurpose()) {
                // Null-checked first, always: an image whose household is gone has to be readable
                // by nobody rather than by anybody holding its uid.
                case GROUP_PHOTO, TASK_PHOTO, COMPLETION_PHOTO -> upload.getGroupId() != null
                        && groupIds.contains(upload.getGroupId());
                // An avatar is rendered on rosters, member pickers and the trail, so it is readable
                // by the household rather than by its owner alone - but by nobody further out.
                case USER_PHOTO -> isRequester(upload) || (upload.getUserId() != null
                        && sharedUploaderIds.contains(upload.getUserId()));
            };
        }

        private boolean isRequester(Upload upload) {
            return callerUserId != null && callerUserId.equals(upload.getUserId());
        }
    }
}
