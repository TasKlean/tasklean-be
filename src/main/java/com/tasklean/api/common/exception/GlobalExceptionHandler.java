package com.tasklean.api.common.exception;

import com.tasklean.api.common.ApiResponse;
import com.tasklean.api.common.ErrorCodes;
import com.tasklean.api.common.ErrorMessages;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.sql.SQLException;
import java.util.stream.Collectors;

/**
 * Central exception handling for all controllers. Maps exceptions to the {@link ApiResponse}
 * envelope with the correct HTTP status. Only failed authentication (401, WARN) and the
 * catch-all (500, ERROR + stack trace) log explicitly; 4xx handlers rely on the
 * request-summary line from {@code RequestLoggingFilter}.
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** Spring's own code for a field error raised because the value could not be converted. */
    private static final String TYPE_MISMATCH = "typeMismatch";

    /**
     * Maps a missing resource to 404.
     *
     * @param ex the thrown exception
     * @return a 404 response with the exception message
     */
    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotFound(ResourceNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResponse.error(ex.getMessage()));
    }

    /**
     * Maps a duplicate/conflicting resource to 409.
     *
     * @param ex the thrown exception
     * @return a 409 response with the exception message
     */
    @ExceptionHandler(DuplicateResourceException.class)
    public ResponseEntity<ApiResponse<Void>> handleDuplicate(DuplicateResourceException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiResponse.error(ex.getMessage()));
    }

    /**
     * Maps a violated domain invariant to 409.
     *
     * @param ex the thrown exception
     * @return a 409 response with the exception message
     */
    @ExceptionHandler(BusinessRuleException.class)
    public ResponseEntity<ApiResponse<Void>> handleBusinessRule(BusinessRuleException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ex.getCode() == null
                        ? ApiResponse.error(ex.getMessage())
                        : ApiResponse.error(ex.getMessage(), ex.getCode()));
    }

    /**
     * Maps a request that is well-formed but unusable against stored state to 400, attaching its
     * {@code code} when it has one so the client can tell "retry the upload" from "fix the form".
     *
     * @param ex the thrown exception
     * @return a 400 response with the message and, when set, the exception's error code
     */
    @ExceptionHandler(InvalidRequestException.class)
    public ResponseEntity<ApiResponse<Void>> handleInvalidRequest(InvalidRequestException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ex.getCode() == null
                        ? ApiResponse.error(ex.getMessage())
                        : ApiResponse.error(ex.getMessage(), ex.getCode()));
    }

    /**
     * Maps a coded authentication failure to 401, attaching its {@code code} so the client can
     * branch on a constant rather than matching the message. More specific than
     * {@link #handleBadCredentials} (its superclass), so Spring routes every subclass here.
     *
     * @param ex the thrown exception
     * @return a 401 response with the message and the exception's error code
     */
    @ExceptionHandler(AuthFailureException.class)
    public ResponseEntity<ApiResponse<Void>> handleAuthFailure(AuthFailureException ex) {
        // Security-relevant (failed auth) — WARN, consistent with handleBadCredentials.
        log.warn("Authentication failed: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ApiResponse.error(ex.getMessage(), ex.getCode()));
    }

    /**
     * Maps a failed authentication to 401.
     *
     * @param ex the thrown exception
     * @return a 401 response with the exception message
     */
    @ExceptionHandler(BadCredentialsException.class)
    public ResponseEntity<ApiResponse<Void>> handleBadCredentials(BadCredentialsException ex) {
        // Security-relevant (failed auth) — WARN so it's visible for brute-force monitoring. No stack trace needed.
        log.warn("Authentication failed: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(ApiResponse.error(ex.getMessage()));
    }

    /**
     * Maps an authorization denial (a {@code @PreAuthorize} check that failed) to 403. The caller
     * is authenticated but lacks permission; a generic message is returned so policy details aren't leaked.
     *
     * @param ex the thrown exception
     * @return a 403 response with a generic access-denied message
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleAccessDenied(AccessDeniedException ex) {
        // Security-relevant (authorization failure) — WARN for monitoring; no internal detail leaked.
        log.warn("Access denied: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ApiResponse.error(ErrorMessages.ACCESS_DENIED));
    }

    /**
     * Maps an unreadable request body (malformed JSON, or an invalid enum value like an unknown role) to 400.
     *
     * @return a 400 response with a generic malformed-request message
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnreadableBody() {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(ErrorMessages.MALFORMED_REQUEST));
    }

    /**
     * Maps a request parameter or path variable that can't be converted to the expected type
     * to 400.
     *
     * @return a 400 response with a generic malformed-request message
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch() {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(ErrorMessages.MALFORMED_REQUEST));
    }

    /**
     * Maps a request to a known path with an unsupported HTTP method (e.g. GET on a POST-only
     * endpoint) to 405, instead of letting it fall through to the error page.
     *
     * @return a 405 response with a generic method-not-allowed message
     */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleMethodNotAllowed() {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(ApiResponse.error(ErrorMessages.METHOD_NOT_ALLOWED));
    }

    /**
     * Maps an unknown route (no matching controller or static resource) to 404 in our envelope.
     *
     * @return a 404 response with the endpoint-not-found message
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleNoResource() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResponse.error(ErrorMessages.ENDPOINT_NOT_FOUND));
    }

    /**
     * Maps bean-validation failures on a request body, or on query parameters bound as an object,
     * to 400, joining field errors into one message.
     *
     * @param ex the validation exception
     * @return a 400 response listing the field errors
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidation(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(e -> e.getField() + ": " + fieldMessage(e))
                .collect(Collectors.joining(", "));
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(message));
    }

    // A value that would not convert at all carries Spring's own message, which names the target
    // class and the package it sits in. The caller is told which field, not what we are built of.
    private String fieldMessage(FieldError error) {
        return TYPE_MISMATCH.equals(error.getCode())
                ? ErrorMessages.NOT_A_VALID_VALUE
                : error.getDefaultMessage();
    }

    /**
     * Maps a write the database refused - a value too long for its column, or a unique constraint a
     * race slipped past - to 400, so a field that no {@code @Size} covers yet fails as a bad request
     * instead of an internal error. The message stays generic: naming the constraint would tell the
     * caller whether an address already has an account.
     *
     * @param ex the thrown exception
     * @return a 400 response with a generic malformed-request message
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataIntegrityViolation(DataIntegrityViolationException ex) {
        // Only the SQL state: a unique-violation message quotes the offending value, which is PII.
        Throwable cause = ex.getMostSpecificCause();
        String sqlState = cause instanceof SQLException sql ? sql.getSQLState() : "unknown";
        log.warn("Database rejected a write: sqlState={}", sqlState);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(ErrorMessages.MALFORMED_REQUEST));
    }

    /**
     * Maps a failed send of an email the flow depends on to 503. Separate from the catch-all so the
     * caller learns the request is worth retrying, and so it is not logged as an internal fault -
     * {@link com.tasklean.api.common.email.EmailService} has already logged the provider's reason.
     *
     * @param ex the thrown exception
     * @return a 503 response with the message and {@code EMAIL_DELIVERY_FAILED}
     */
    @ExceptionHandler(EmailDeliveryException.class)
    public ResponseEntity<ApiResponse<Void>> handleEmailDelivery(EmailDeliveryException ex) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiResponse.error(ex.getMessage(), ErrorCodes.EMAIL_DELIVERY_FAILED));
    }

    /**
     * A notification the flow depends on could not be handed to the broker.
     *
     * @param ex the thrown exception
     * @return a 503 response with the message and {@code NOTIFICATION_HANDOFF_FAILED}
     */
    @ExceptionHandler(NotificationHandoffException.class)
    public ResponseEntity<ApiResponse<Void>> handleNotificationHandoff(
            NotificationHandoffException ex) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiResponse.error(ex.getMessage(), ErrorCodes.NOTIFICATION_HANDOFF_FAILED));
    }

    /**
     * Catch-all for anything unhandled above: the only path that logs a full stack trace and the only
     * one that returns a generic message — internal details (exception type, SQL, etc.) are never leaked
     * to the client. The MDC context (requestId/userId) on the log line ties it back to the exact request.
     *
     * @param ex the unhandled exception
     * @return a 500 response with a generic error message
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpected(Exception ex) {
        log.error("Unhandled exception", ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResponse.error(ErrorMessages.INTERNAL_ERROR));
    }
}
