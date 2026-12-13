package com.tasklean.api.domain.notification.dispatch;

/**
 * The names the broker's topology is built from. Constants rather than literals because a producer,
 * a listener and the topology declaration all have to agree on the same string.
 */
public final class NotificationQueues {

    /** Everything a producer raises goes here; the dispatcher is the only consumer. */
    public static final String EXCHANGE = "tasklean.notifications";

    /** Where a message goes when its queue has given up on it. */
    public static final String DEAD_LETTER_EXCHANGE = "tasklean.notifications.dlx";

    public static final String EVENTS = "notification.events";
    public static final String TRANSACTIONAL_EMAIL = "notification.email.transactional";
    public static final String ACCOUNT_EMAIL = "notification.email.account";
    public static final String PUSH = "notification.push";

    /** A parked message keeps its queue's name with this suffix, so its origin stays obvious. */
    public static final String DLQ_SUFFIX = ".dlq";

    private NotificationQueues() {
    }

    /**
     * The dead-letter queue belonging to one queue.
     *
     * @param queue the queue's name
     * @return the name of the queue its failures are parked on
     */
    public static String deadLetterOf(String queue) {
        return queue + DLQ_SUFFIX;
    }
}
