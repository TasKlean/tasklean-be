package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.groupmember.GroupRole;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** The audience rules, including the one that drops whoever caused the event. */
class RecipientResolverTest {

    private final RecipientResolver resolver = new RecipientResolver();

    private final GroupMember alice = member("m-alice", GroupRole.GROUP_ADMIN);
    private final GroupMember bob = member("m-bob", GroupRole.GROUP_MEMBER);
    private final GroupMember cara = member("m-cara", GroupRole.GROUP_MEMBER);
    private final List<GroupMember> roster = List.of(alice, bob, cara);

    private GroupMember member(String uid, GroupRole role) {
        return GroupMember.builder().uid(uid).role(role).isActive(true).build();
    }

    private NotificationContext.NotificationContextBuilder context() {
        return NotificationContext.builder().groupUid("g-1").groupName("Flat");
    }

    @Test
    void resolve_selfRule_reachesOnlyTheTarget() {
        NotificationContext context = context().actorMemberUid("m-alice")
                .targetMemberUid("m-bob").build();

        List<GroupMember> recipients =
                resolver.resolve(NotificationEvent.TASK_ASSIGNED, context, roster);

        assertThat(recipients).containsExactly(bob);
    }

    @Test
    void resolve_stakeRule_reachesOnlyTheNamedMemberships() {
        NotificationContext context = context().actorMemberUid("m-alice")
                .taskUid("t-1").stakeMemberUids(Set.of("m-bob", "m-cara")).build();

        List<GroupMember> recipients =
                resolver.resolve(NotificationEvent.ROUND_COMPLETED, context, roster);

        assertThat(recipients).containsExactly(bob, cara);
    }

    @Test
    void resolve_groupRule_reachesEveryoneButTheActor() {
        NotificationContext context = context().actorMemberUid("m-bob").taskUid("t-1").build();

        List<GroupMember> recipients =
                resolver.resolve(NotificationEvent.TASK_CLAIMED, context, roster);

        assertThat(recipients).containsExactly(alice, cara);
    }

    @Test
    void resolve_adminsRule_reachesOnlyAdmins() {
        NotificationContext context = context().actorMemberUid("m-bob").build();

        List<GroupMember> recipients =
                resolver.resolve(NotificationEvent.INVITE_CODE_ROTATED, context, roster);

        assertThat(recipients).containsExactly(alice);
    }

    @Test
    void resolve_actorIsDroppedFromTheirOwnEvent() {
        NotificationContext context = context().actorMemberUid("m-bob")
                .taskUid("t-1").stakeMemberUids(Set.of("m-bob", "m-cara")).build();

        List<GroupMember> recipients =
                resolver.resolve(NotificationEvent.ROUND_COMPLETED, context, roster);

        assertThat(recipients).containsExactly(cara);
    }

    @Test
    void resolve_includeActorEvent_keepsTheActor() {
        NotificationContext context = context().actorMemberUid("m-alice").taskUid("t-1").build();

        List<GroupMember> recipients =
                resolver.resolve(NotificationEvent.TASK_RELEASED, context, roster);

        assertThat(recipients)
                .as("a sole admin who removed somebody still has to hear the tasks came loose")
                .containsExactly(alice);
    }

    @Test
    void resolve_selfElseGroup_withAnAssignee_reachesOnlyThem() {
        NotificationContext context = context().taskUid("t-1").targetMemberUid("m-cara").build();

        List<GroupMember> recipients =
                resolver.resolve(NotificationEvent.TASK_DUE_NOW, context, roster);

        assertThat(recipients).containsExactly(cara);
    }

    @Test
    void resolve_selfElseGroup_unassigned_reachesTheWholeGroup() {
        NotificationContext context = context().taskUid("t-1").build();

        List<GroupMember> recipients =
                resolver.resolve(NotificationEvent.TASK_DUE_NOW, context, roster);

        assertThat(recipients)
                .as("nobody was told it is theirs, so the group hears it rather than nobody")
                .containsExactly(alice, bob, cara);
    }

    @Test
    void resolve_stakeholderWhoHasLeft_isDropped() {
        NotificationContext context = context().actorMemberUid("m-alice")
                .taskUid("t-1").stakeMemberUids(Set.of("m-bob", "m-gone")).build();

        List<GroupMember> recipients =
                resolver.resolve(NotificationEvent.ROUND_COMPLETED, context, roster);

        assertThat(recipients)
                .as("the roster holds active memberships only, so somebody who left falls out "
                        + "rather than being notified about a group they are no longer in")
                .containsExactly(bob);
    }

    @Test
    void resolve_twoRules_reachesTheUnionWithoutDuplicates() {
        NotificationContext context = context().taskUid("t-1")
                .stakeMemberUids(Set.of("m-alice", "m-bob")).build();

        List<GroupMember> recipients =
                resolver.resolve(NotificationEvent.ROUND_MISSED, context, roster);

        assertThat(recipients)
                .as("alice is both a stakeholder and the admin, and hears about it once")
                .containsExactly(alice, bob);
    }
}
