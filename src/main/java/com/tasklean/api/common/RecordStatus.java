package com.tasklean.api.common;

/**
 * Which rows a list endpoint returns, for the entities that are soft-deleted rather than removed.
 * A deleted row keeps its history, so a client sometimes has to reach it - to name it on the audit
 * trail, or to offer it as a filter on one.
 */
public enum RecordStatus {

    /** Only the rows that are still live. */
    ACTIVE,

    /** Only the rows that have been deleted. */
    DELETED,

    /** Every row the household has ever had, deleted or not. */
    ALL;

    /**
     * Resolves the status to apply when a caller may not have sent one.
     *
     * @param status the requested status, possibly absent
     * @return the status, or {@code ACTIVE} when none was given
     */
    // "status=" with nothing after it binds an enum to null, so a field initializer on the request
    // only covers the parameter being left out altogether.
    public static RecordStatus orActive(RecordStatus status) {
        return status == null ? ACTIVE : status;
    }
}
