package com.tasklean.api.common.exception;

/**
 * Thrown when a notification somebody is waiting on could not be handed to the broker. Surfaces as
 * a 503 and takes the domain change down with it, so the caller retries rather than being left with
 * a half-done request and no notice of it.
 */
public class NotificationHandoffException extends RuntimeException {

    /**
     * @param message the user-facing message to return
     * @param cause   the broker failure that caused it
     */
    public NotificationHandoffException(String message, Throwable cause) {
        super(message, cause);
    }
}
