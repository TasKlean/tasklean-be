package com.tasklean.api.security.ratelimit;

import com.tasklean.api.auth.jwt.AuthPrincipal;
import com.tasklean.api.common.ErrorMessages;
import com.tasklean.api.common.web.ClientIpResolver;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.NonNull;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * Token-bucket rate limiting (Bucket4j). Runs after {@link com.tasklean.api.auth.jwt.JwtAuthenticationFilter}
 * so it can key by user id when authenticated. An authenticated request must pass <em>both</em> a
 * per-user and a per-IP bucket; an unauthenticated request is limited per IP by the endpoint's tier.
 * On rejection it writes a 429 with a {@code Retry-After} header - filters run before Spring MVC,
 * so it renders the JSON envelope itself rather than relying on {@code GlobalExceptionHandler}.
 *
 * <p>Per-IP keys come from {@link ClientIpResolver}, never from {@code getRemoteAddr()} directly:
 * behind Cloudflare the socket address is an edge node shared by unrelated users, which would make
 * one abuser's quota everybody's. The resolver yields the end user's address for our own frontend's
 * traffic and the caller's own for anyone else, and neither can be forged.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RateLimitFilter extends OncePerRequestFilter {

    // The one tier keyed on part of the path rather than a whole one, so the halves are named.
    private static final String TASKS_PREFIX = "/api/tasks/";
    private static final String NUDGE_SUFFIX = "/nudge";

    private final RateLimitProperties properties;
    private final BucketRegistry bucketRegistry;
    private final ClientIpResolver clientIpResolver;

    /**
     * Consumes a token from each applicable bucket; on the first exhausted bucket, responds 429.
     *
     * @param request     the incoming request
     * @param response    the response
     * @param filterChain the remaining chain
     * @throws ServletException if the downstream chain fails
     * @throws IOException      if writing the 429 body fails
     */
    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        ClientIpResolver.ResolvedIp client = clientIpResolver.resolve(request);
        String ip = clientIpResolver.throttleKey(client.ip());
        Long userId = currentUserId();

        for (LimitCheck check : checksFor(request.getRequestURI(), ip, userId)) {
            Bucket bucket = bucketRegistry.resolve(check.key(), check.tier());
            ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
            if (!probe.isConsumed()) {
                reject(response, probe.getNanosToWaitForRefill(), check.name(), ip, userId, client.trustedHop());
                return;
            }
        }
        filterChain.doFilter(request, response);
    }

    /**
     * Skips rate limiting entirely when disabled, and for infrastructure paths (health, error).
     *
     * @param request the incoming request
     * @return {@code true} to bypass this filter
     */
    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        if (!properties.isEnabled()) {
            return true;
        }
        String path = request.getRequestURI();
        // API docs are developer traffic
        return path.startsWith("/actuator/")
                || path.equals("/error")
                || path.startsWith("/v3/api-docs")
                || path.startsWith("/swagger-ui");
    }

    private List<LimitCheck> checksFor(String path, String ip, Long userId) {
        if (userId != null) {
            // Authenticated: must pass both the per-user quota and a per-IP backstop.
            LimitCheck perUser = new LimitCheck("apiUser", "apiUser:" + userId, properties.getApiPerUser());
            LimitCheck perIp = new LimitCheck("apiIp", "apiIp:" + ip, properties.getApiPerIp());

            // Other special authenticated checks
            if (path.equals("/api/uploads")) {
                // Only the POST lives at this exact path. Reading an image is an item path, so it
                // stays on the api tiers, since one screen reads many.
                return List.of(perUser, perIp, new LimitCheck("upload", "upload:" + userId, properties.getUpload()));
            }
            if (path.equals("/api/groups/join")) {
                // Redeeming an invite code is guessable, so it adds a tighter quota on top.
                return List.of(perUser, perIp, new LimitCheck("join", "join:" + userId, properties.getJoin()));
            }
            if (path.equals("/api/notifications/summary")) {
                // Polled rather than clicked, so it gets a quota of its own instead of spending
                // the api tier a whole screen's worth of reads also needs.
                return List.of(perUser, perIp, new LimitCheck("notificationSummary",
                        "notificationSummary:" + userId, properties.getNotificationSummary()));
            }
            String nudgedTask = nudgedTaskUid(path);
            if (nudgedTask != null) {
                // Two quotas, the broader one first. Per task alone bounds nothing - a group
                // with fifty tasks is fifty nudges at one member - and a key carrying a uid
                // the caller invented would otherwise mint a fresh bucket per attempt.
                return List.of(perUser, perIp,
                        new LimitCheck("nudge", "nudge:" + userId, properties.getNudge()),
                        new LimitCheck("nudgeTask", "nudgeTask:" + userId + ":" + nudgedTask,
                                properties.getNudgeTask()));
            }

            return List.of(perUser, perIp);
        }
        if (path.equals("/api/auth/register")) {
            return List.of(new LimitCheck("register", "register:" + ip, properties.getRegister()));
        }
        if (path.equals("/api/auth/refresh")) {
            return List.of(new LimitCheck("refresh", "refresh:" + ip, properties.getRefresh()));
        }
        if (path.equals("/api/auth/forgot-password")) {
            return List.of(new LimitCheck("forgotPassword", "forgotPassword:" + ip, properties.getForgotPassword()));
        }
        if (path.equals("/api/auth/reset-password")) {
            return List.of(new LimitCheck("resetPassword", "resetPassword:" + ip, properties.getResetPassword()));
        }
        if (path.equals("/api/auth/2fa/verify")) {
            return List.of(new LimitCheck("twoFactor", "twoFactor:" + ip, properties.getTwoFactor()));
        }
        if (path.startsWith("/api/auth/")) {
            return List.of(new LimitCheck("auth", "auth:" + ip, properties.getAuth()));
        }
        return List.of(new LimitCheck("apiIp", "apiIp:" + ip, properties.getApiPerIp()));
    }

    // The nudged task's uid, or null when the path is not exactly /api/tasks/{uid}/nudge. The
    // length test is what keeps /api/tasks/nudge - which carries both halves and nothing
    // between them - from indexing past the end.
    private String nudgedTaskUid(String path) {
        if (path.length() <= TASKS_PREFIX.length() + NUDGE_SUFFIX.length()
                || !path.startsWith(TASKS_PREFIX) || !path.endsWith(NUDGE_SUFFIX)) {
            return null;
        }
        String uid = path.substring(TASKS_PREFIX.length(), path.length() - NUDGE_SUFFIX.length());
        // A deeper path would otherwise carry a slash into the bucket key.
        return uid.indexOf('/') >= 0 ? null : uid;
    }

    private void reject(HttpServletResponse response, long nanosToWait, String tier, String ip, Long userId,
                        boolean trustedHop) throws IOException {
        long retryAfterSeconds = Math.max(1, nanosToWait / 1_000_000_000L);
        // Security-relevant (possible abuse) → WARN for monitoring. trustedHop tells a 429 keyed on a
        // real user apart from one keyed on infrastructure, where unrelated users share the bucket.
        log.warn("Rate limit exceeded: tier={} ip={} trustedHop={} userId={}", tier, ip, trustedHop, userId);
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        // Raw JSON to match the ApiResponse envelope — avoids an ObjectMapper dependency in the filter layer.
        response.getWriter().write("{\"success\":false,\"message\":\"" + ErrorMessages.RATE_LIMITED + "\",\"data\":null}");
    }

    private Long currentUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof AuthPrincipal principal ? principal.userId() : null;
    }

    private record LimitCheck(String name, String key, RateLimitProperties.Tier tier) {
    }
}
