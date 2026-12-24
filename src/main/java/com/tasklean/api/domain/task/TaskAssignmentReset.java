package com.tasklean.api.domain.task;

import com.tasklean.api.domain.groupmember.GroupMember;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * Hands a chore back to whoever it normally belongs to once a round is over. The assignee answers
 * who has this round, the default answers whose chore it is, and a round ending returns one to the
 * other.
 *
 * <p>Its own component because two paths end a round - somebody recording one, and the sweeper
 * writing off one nobody did - and a chore must come back the same way down both.
 */
@Component
@RequiredArgsConstructor
public class TaskAssignmentReset {

    private final TaskNotifications taskNotifications;

    /**
     * Hands the chore back to its default assignee, which may be nobody at all.
     *
     * @param task the chore whose round has ended
     * @return {@code true} if the chore changed hands, so a caller can record that it did
     */
    public boolean toDefault(Task task) {
        Long outgoing = idOf(task.getAssignedTo());
        GroupMember owner = task.getDefaultAssignee();
        task.setAssignedTo(owner);
        boolean changedHands = !Objects.equals(outgoing, idOf(owner));
        // Told here rather than by each caller, for the reason the hand-back itself lives here:
        // every path that ends one must hand the chore back the same way, this one included. Only
        // where somebody is waiting at the other end - a chore handed back to nobody is news to
        // nobody, and the event names a person.
        if (changedHands && owner != null) {
            taskNotifications.handedBack(task, owner);
        }
        return changedHands;
    }

    // Compared by id: two loads of one row are not the same object, so comparing the entities
    // would call every hand-back a change.
    private Long idOf(GroupMember member) {
        return member != null ? member.getIdGroupMember() : null;
    }
}
