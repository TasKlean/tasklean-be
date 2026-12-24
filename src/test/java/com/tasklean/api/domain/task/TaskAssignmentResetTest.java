package com.tasklean.api.domain.task;

import com.tasklean.api.domain.groupmember.GroupMember;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** Who is told when a round ends and the chore goes back to whoever it belongs to. */
@ExtendWith(MockitoExtension.class)
class TaskAssignmentResetTest {

    @Mock
    private TaskNotifications taskNotifications;

    @InjectMocks
    private TaskAssignmentReset assignmentReset;

    @Test
    void toDefault_choreGoesBackToItsOwner_tellsThem() {
        Task task = task(member(1L), member(2L));

        assertThat(assignmentReset.toDefault(task)).isTrue();

        verify(taskNotifications).handedBack(task, task.getDefaultAssignee());
    }

    @Test
    void toDefault_ownerAlreadyHadIt_tellsNobody() {
        Task task = task(member(2L), member(2L));

        assertThat(assignmentReset.toDefault(task)).isFalse();

        // A chore that comes back to the same person every round would otherwise notify them
        // every round, for ever.
        verifyNoInteractions(taskNotifications);
    }

    @Test
    void toDefault_noOwnerToGoBackTo_tellsNobody() {
        Task task = task(member(1L), null);

        assertThat(assignmentReset.toDefault(task)).isTrue();

        // It really did change hands, so the caller still records it - but it went to nobody, and
        // the event names a person.
        verify(taskNotifications, never()).handedBack(any(), any());
    }

    private Task task(GroupMember holder, GroupMember owner) {
        return Task.builder().idTask(1L).uid("tsk-1").assignedTo(holder).defaultAssignee(owner).build();
    }

    private GroupMember member(Long id) {
        return GroupMember.builder().idGroupMember(id).uid("gm-" + id).build();
    }
}
