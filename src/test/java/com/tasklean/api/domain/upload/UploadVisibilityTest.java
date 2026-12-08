package com.tasklean.api.domain.upload;

import com.tasklean.api.auth.jwt.AuthPrincipal;
import com.tasklean.api.domain.groupmember.GroupMemberRepository;
import com.tasklean.api.domain.user.UserRole;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The read rule for an uploaded image, shared by the single read and the batch. Two things matter
 * here: the rule itself, and that the audience behind it costs the same for a hundred images as
 * for one.
 */
@ExtendWith(MockitoExtension.class)
class UploadVisibilityTest {

    @Mock
    private GroupMemberRepository groupMemberRepository;

    @InjectMocks
    private UploadVisibility uploadVisibility;

    private static final Long CALLER_ID = 1L;
    private static final Long OTHER_USER_ID = 2L;
    private static final Long GROUP_ID = 10L;
    private static final Long OTHER_GROUP_ID = 99L;

    private static final AuthPrincipal CALLER =
            new AuthPrincipal(CALLER_ID, "usr-1", "user@example.com", UserRole.USER);

    private static Upload upload(UploadPurpose purpose, UploadStatus status, Long userId, Long groupId) {
        return Upload.builder().uid("upl-1").purpose(purpose).status(status)
                .userId(userId).groupId(groupId).build();
    }

    private void callerIsIn(Long... groupIds) {
        when(groupMemberRepository.findActiveGroupIds(CALLER_ID)).thenReturn(List.of(groupIds));
    }

    private void sharesAHouseholdWith(Long userId, boolean shares) {
        when(groupMemberRepository.findActiveMembersOfGroups(Set.of(userId), Set.of(GROUP_ID)))
                .thenReturn(shares ? List.of(userId) : List.of());
    }

    @Test
    void mayRead_attachedGroupPhotoOfTheCallersHousehold_isAllowed() {
        callerIsIn(GROUP_ID);

        assertThat(uploadVisibility.mayRead(
                upload(UploadPurpose.GROUP_PHOTO, UploadStatus.ATTACHED, OTHER_USER_ID, GROUP_ID),
                CALLER)).isTrue();
    }

    @Test
    void mayRead_attachedGroupPhotoOfAnotherHousehold_isRefused() {
        callerIsIn(GROUP_ID);

        assertThat(uploadVisibility.mayRead(
                upload(UploadPurpose.GROUP_PHOTO, UploadStatus.ATTACHED, OTHER_USER_ID, OTHER_GROUP_ID),
                CALLER)).isFalse();
    }

    @Test
    void mayRead_attachedPhotoWhoseHouseholdIsGone_isRefusedRatherThanOpenedToEveryone() {
        callerIsIn(GROUP_ID);

        // The whole rule is "as visible as the thing it hangs on". With nothing to hang on, that
        // has to resolve to nobody - not to anybody holding its uid.
        assertThat(uploadVisibility.mayRead(
                upload(UploadPurpose.GROUP_PHOTO, UploadStatus.ATTACHED, OTHER_USER_ID, null),
                CALLER)).isFalse();
    }

    @Test
    void mayRead_attachedCompletionPhotoWithNoHousehold_isRefused() {
        callerIsIn(GROUP_ID);

        assertThat(uploadVisibility.mayRead(
                upload(UploadPurpose.COMPLETION_PHOTO, UploadStatus.ATTACHED, OTHER_USER_ID, null),
                CALLER)).isFalse();
    }

    @Test
    void mayRead_pendingUploadOfSomebodyElse_isRefusedDespiteTheSharedHousehold() {
        callerIsIn(GROUP_ID);

        // Attached to nothing yet, so membership cannot stand in for ownership.
        assertThat(uploadVisibility.mayRead(
                upload(UploadPurpose.GROUP_PHOTO, UploadStatus.PENDING, OTHER_USER_ID, GROUP_ID),
                CALLER)).isFalse();
    }

    @Test
    void mayRead_ownPendingUpload_isAllowed() {
        callerIsIn(GROUP_ID);

        assertThat(uploadVisibility.mayRead(
                upload(UploadPurpose.GROUP_PHOTO, UploadStatus.PENDING, CALLER_ID, GROUP_ID),
                CALLER)).isTrue();
    }

    @Test
    void mayRead_avatarOfSomebodySharingAHousehold_isAllowed() {
        callerIsIn(GROUP_ID);
        sharesAHouseholdWith(OTHER_USER_ID, true);

        // An avatar carries no group of its own: it is rendered on rosters and pickers, so its
        // audience is the households its owner is in.
        assertThat(uploadVisibility.mayRead(
                upload(UploadPurpose.USER_PHOTO, UploadStatus.ATTACHED, OTHER_USER_ID, null),
                CALLER)).isTrue();
    }

    @Test
    void mayRead_avatarOfAStranger_isRefused() {
        callerIsIn(GROUP_ID);
        sharesAHouseholdWith(OTHER_USER_ID, false);

        assertThat(uploadVisibility.mayRead(
                upload(UploadPurpose.USER_PHOTO, UploadStatus.ATTACHED, OTHER_USER_ID, null),
                CALLER)).isFalse();
    }

    @Test
    void mayRead_platformAdmin_readsAcrossHouseholdsWithoutARosterRead() {
        AuthPrincipal admin = new AuthPrincipal(CALLER_ID, "usr-1", "a@example.com", UserRole.ADMIN);

        // The same span the single read's own hasRole('ADMIN') already admits.
        assertThat(uploadVisibility.mayRead(
                upload(UploadPurpose.GROUP_PHOTO, UploadStatus.ATTACHED, OTHER_USER_ID, OTHER_GROUP_ID),
                admin)).isTrue();
        verifyNoInteractions(groupMemberRepository);
    }

    @Test
    void mayRead_noCaller_isRefusedWithoutARosterRead() {
        assertThat(uploadVisibility.mayRead(
                upload(UploadPurpose.GROUP_PHOTO, UploadStatus.ATTACHED, OTHER_USER_ID, GROUP_ID),
                null)).isFalse();
        verifyNoInteractions(groupMemberRepository);
    }

    @Test
    void audienceFor_aHundredImages_costsTheSameOneQueryAsOne() {
        callerIsIn(GROUP_ID);
        List<Upload> many = IntStream.range(0, 100)
                .mapToObj(i -> upload(UploadPurpose.TASK_PHOTO, UploadStatus.ATTACHED, OTHER_USER_ID, GROUP_ID))
                .toList();

        UploadVisibility.Audience audience = uploadVisibility.audienceFor(many, CALLER);

        assertThat(many).allMatch(audience::allows);
        verify(groupMemberRepository, times(1)).findActiveGroupIds(CALLER_ID);
        // No avatar in the batch, so nobody is asked who shares a household.
        verify(groupMemberRepository, never()).findActiveMembersOfGroups(anyCollection(), anyCollection());
    }

    @Test
    void audienceFor_callerInNoHousehold_doesNotRunAnEmptyInClause() {
        when(groupMemberRepository.findActiveGroupIds(CALLER_ID)).thenReturn(List.of());
        Upload avatar = upload(UploadPurpose.USER_PHOTO, UploadStatus.ATTACHED, OTHER_USER_ID, null);

        // Postgres refuses an `in ()` outright, so a missing side is answered without the query.
        assertThat(uploadVisibility.audienceFor(List.of(avatar), CALLER).allows(avatar)).isFalse();
        verify(groupMemberRepository, never()).findActiveMembersOfGroups(anyCollection(), anyCollection());
    }

    @Test
    void attachedToGroup_anAttachedPictureOfThatHousehold_isSignable() {
        Upload upload = Upload.builder()
                .status(UploadStatus.ATTACHED)
                .purpose(UploadPurpose.TASK_PHOTO)
                .groupId(GROUP_ID)
                .build();

        assertThat(uploadVisibility.attachedToGroup(upload, GROUP_ID)).isTrue();
    }

    @Test
    void attachedToGroup_aPictureOfAnotherHousehold_isNot() {
        Upload upload = Upload.builder()
                .status(UploadStatus.ATTACHED)
                .purpose(UploadPurpose.TASK_PHOTO)
                .groupId(99L)
                .build();

        assertThat(uploadVisibility.attachedToGroup(upload, GROUP_ID)).isFalse();
    }

    @Test
    void attachedToGroup_stillPending_isNotSignable() {
        Upload upload = Upload.builder()
                .status(UploadStatus.PENDING)
                .purpose(UploadPurpose.TASK_PHOTO)
                .groupId(GROUP_ID)
                .build();

        // Nothing has been uploaded to it yet, so a URL for it would resolve to no object.
        assertThat(uploadVisibility.attachedToGroup(upload, GROUP_ID)).isFalse();
    }

    @Test
    void attachedToGroup_alreadySwept_isNotSignable() {
        Upload upload = Upload.builder()
                .status(UploadStatus.DELETED)
                .purpose(UploadPurpose.TASK_PHOTO)
                .groupId(GROUP_ID)
                .build();

        assertThat(uploadVisibility.attachedToGroup(upload, GROUP_ID)).isFalse();
    }

    @Test
    void attachedToGroup_aPictureWithNoHousehold_isNotSignable() {
        Upload upload = Upload.builder()
                .status(UploadStatus.ATTACHED)
                .purpose(UploadPurpose.USER_PHOTO)
                .groupId(null)
                .build();

        // Fails closed: an avatar hangs on a person, so it is never signed into a group read.
        assertThat(uploadVisibility.attachedToGroup(upload, GROUP_ID)).isFalse();
    }

    @Test
    void attachedToGroup_nothingAtAll_isNotSignable() {
        assertThat(uploadVisibility.attachedToGroup(null, GROUP_ID)).isFalse();
    }
}
