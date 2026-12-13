package com.tasklean.api.domain.notification.dispatch;

import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.catalog.RecipientRule;
import com.tasklean.api.domain.groupmember.GroupMember;
import com.tasklean.api.domain.groupmember.GroupRole;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Turns an event's recipient rules into the memberships that should hear about it.
 *
 * <p>The roster arrives as an argument rather than being read here, so this is a pure function of
 * what it is handed and provable without a mock. It is also the one place the actor is dropped
 * from their own event.
 */
@Component
public class RecipientResolver {

    /**
     * Resolves who hears about an occurrence. Rules are applied as a union, so an event declaring
     * both stake and admins reaches each of them once.
     *
     * @param event   the event being raised, carrying its recipient rules and actor policy
     * @param context the occurrence, naming the target and the memberships with a stake
     * @param roster  the group's active memberships
     * @return the memberships to notify, in roster order and without duplicates
     */
    public List<GroupMember> resolve(NotificationEvent event, NotificationContext context,
                                     List<GroupMember> roster) {
        Set<GroupMember> recipients = new LinkedHashSet<>();
        for (RecipientRule rule : event.getRecipients()) {
            recipients.addAll(apply(rule, context, roster));
        }

        // Nobody needs their own action read back to them. The exception is an event about a side
        // effect its actor did not ask for, which declares itself.
        if (!event.isIncludeActor() && context.actorMemberUid() != null) {
            recipients.removeIf(member -> context.actorMemberUid().equals(member.getUid()));
        }

        return List.copyOf(recipients);
    }

    private List<GroupMember> apply(RecipientRule rule, NotificationContext context,
                                    List<GroupMember> roster) {
        return switch (rule) {
            case SELF -> target(context, roster);
            case STAKE -> stake(context, roster);
            case GROUP -> roster;
            case ADMINS -> admins(roster);
            // A reminder has one person to chase only once the task is assigned. Unassigned,
            // nobody has been told it is theirs, so the group hears it rather than nobody.
            case SELF_ELSE_GROUP -> {
                List<GroupMember> self = target(context, roster);
                yield self.isEmpty() ? roster : self;
            }
        };
    }

    // A membership that has since left the group is not in the roster, so it drops out here
    // rather than being notified about a group it is no longer in.
    private List<GroupMember> target(NotificationContext context, List<GroupMember> roster) {
        if (context.targetMemberUid() == null) {
            return List.of();
        }
        return roster.stream()
                .filter(member -> context.targetMemberUid().equals(member.getUid()))
                .toList();
    }

    private List<GroupMember> stake(NotificationContext context, List<GroupMember> roster) {
        if (context.stakeMemberUids() == null || context.stakeMemberUids().isEmpty()) {
            return List.of();
        }
        return roster.stream()
                .filter(member -> context.stakeMemberUids().contains(member.getUid()))
                .toList();
    }

    private List<GroupMember> admins(List<GroupMember> roster) {
        return roster.stream()
                .filter(member -> member.getRole() == GroupRole.GROUP_ADMIN)
                .toList();
    }
}
