package com.tasklean.api.auth.verification;

import com.tasklean.api.auth.dto.AuthResponse;
import com.tasklean.api.auth.jwt.JwtService;
import com.tasklean.api.auth.refresh.RefreshTokenService;
import com.tasklean.api.auth.verification.dto.ResendVerificationRequest;
import com.tasklean.api.auth.verification.dto.VerifyEmailRequest;
import com.tasklean.api.common.ErrorMessages;
import com.tasklean.api.domain.auditlog.AuditAction;
import com.tasklean.api.domain.auditlog.AuditLogService;
import com.tasklean.api.domain.notification.catalog.NotificationContext;
import com.tasklean.api.domain.notification.catalog.NotificationEvent;
import com.tasklean.api.domain.notification.dispatch.NotificationHandoff;
import com.tasklean.api.domain.user.User;
import com.tasklean.api.domain.user.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;

/**
 * Handles email verification code generation, sending, and validation.
 * Codes are 6-digit numeric strings with 5-minute expiry.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VerificationService {

    private static final int CODE_EXPIRY_MINUTES = 5;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final EmailVerificationRepository verificationRepository;
    private final UserRepository userRepository;
    private final NotificationHandoff notificationHandoff;
    private final JwtService jwtService;
    private final RefreshTokenService refreshTokenService;
    private final AuditLogService auditLogService;
    private final Clock clock;

    /**
     * Generates a 6-digit code, persists it, and sends it to the user's email.
     * Any existing codes for the user are cleared first.
     *
     * @param user  the user to verify
     * @param event which account event to raise, since the catalog's {@code failsRequest} rides
     *              on it - registration depends on the code arriving, a resend must not betray
     *              that the address exists
     */
    @Transactional
    public void createAndSendVerification(User user, NotificationEvent event) {
        issueCode(user, event);
    }

    /**
     * Validates the code, marks the user verified, clears all their codes, welcomes them by
     * email, and returns a JWT.
     *
     * @param request the email and verification code
     * @return the auth response with access and refresh tokens
     * @throws BadCredentialsException if the email is unknown/already verified or the code is invalid/expired
     */
    @Transactional
    public AuthResponse verifyEmail(VerifyEmailRequest request) {
        User user = userRepository.findByEmail(request.getEmail())
                .filter(u -> !u.getIsEmailVerified())
                .orElseThrow(() -> new BadCredentialsException(ErrorMessages.INVALID_EMAIL_OR_CODE));

        verificationRepository.findTopByUserIdUserAndCodeAndExpiresAtAfterOrderByDateCreatedDesc(
                user.getIdUser(), request.getCode(), LocalDateTime.now(clock)
        ).orElseThrow(() -> new BadCredentialsException(ErrorMessages.INVALID_EMAIL_OR_CODE));

        user.setIsEmailVerified(true);
        userRepository.save(user);

        // Clean up all codes for this user
        verificationRepository.deleteByUserIdUser(user.getIdUser());
        log.info("Email verified: uid={}", user.getUid());
        auditLogService.recordAccountEvent(user.getIdUser(), AuditAction.EMAIL_VERIFIED, "Email verified");

        // Sent here rather than at registration: this is the point the account becomes usable, and
        // a welcome alongside the code the reader still has to enter would be premature.
        notificationHandoff.raiseAccountNotification(NotificationEvent.WELCOME, user.getUid());

        String token = jwtService.generateToken(user);
        String refreshToken = refreshTokenService.createRefreshToken(user);
        return AuthResponse.from(user, token, refreshToken);
    }

    /**
     * Resends a verification code to an unverified user. No-op if the email is unknown or already verified.
     *
     * @param request the email to resend the code to
     */
    @Transactional
    public void resendVerification(ResendVerificationRequest request) {
        // Advisory, unlike registration: this endpoint is a silent no-op for an unknown or already
        // verified address, so failing loudly here would tell a caller which addresses exist.
        userRepository.findByEmail(request.getEmail())
                .filter(user -> !user.getIsEmailVerified())
                .ifPresent(user -> issueCode(user, NotificationEvent.VERIFICATION_CODE_RESENT));
    }

    // Shared by both entry points as a private method rather than one calling the other: a self-call
    // would bypass the Spring proxy, leaving the @Transactional on the inner method silently inert.
    private void issueCode(User user, NotificationEvent event) {
        verificationRepository.deleteByUserIdUser(user.getIdUser());

        String code = generateCode();

        EmailVerification verification = EmailVerification.builder()
                .user(user)
                .code(code)
                .expiresAt(LocalDateTime.now(clock).plusMinutes(CODE_EXPIRY_MINUTES))
                .build();

        verificationRepository.save(verification);
        notificationHandoff.raiseAccountNotification(event, user.getUid(),
                NotificationContext.builder().build(), code);
        // Never log the code itself.
        log.info("Verification code sent: uid={}", user.getUid());
    }

    private String generateCode() {
        return String.format("%06d", RANDOM.nextInt(1_000_000));
    }
}
