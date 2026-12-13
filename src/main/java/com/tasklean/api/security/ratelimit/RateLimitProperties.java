package com.tasklean.api.security.ratelimit;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Rate-limit configuration bound from {@code ratelimit.*}. Each tier is a token bucket that
 * allows {@code capacity} requests and refills its full capacity every {@code refillPeriod}.
 * Defaults suit a single-instance deployment; override any value per environment.
 */
@Configuration
@ConfigurationProperties(prefix = "ratelimit")
@Getter
@Setter
public class RateLimitProperties {

    /** Master switch — set {@code ratelimit.enabled=false} to bypass rate limiting entirely. */
    private boolean enabled = true;

    /** Unauthenticated auth endpoints (login, verify, resend, google) — keyed by IP. */
    private Tier auth = new Tier(10, Duration.ofMinutes(1));

    /** Registration — keyed by IP (spam-account prevention). */
    private Tier register = new Tier(5, Duration.ofHours(1));

    /** Token refresh — keyed by IP. */
    private Tier refresh = new Tier(20, Duration.ofMinutes(1));

    /** Forgot-password — keyed by IP (strict; each call can send an email, so limit email-bombing). */
    private Tier forgotPassword = new Tier(5, Duration.ofHours(1));

    /** Reset-password — keyed by IP (caps token-guessing attempts). */
    private Tier resetPassword = new Tier(10, Duration.ofMinutes(1));

    /**
     * Two-factor code verification — keyed by IP. The per-challenge attempt cap already limits one
     * sign-in; this caps guessing across fresh challenges.
     */
    private Tier twoFactor = new Tier(10, Duration.ofMinutes(1));

    /** Authenticated API calls — keyed by user id. */
    private Tier apiPerUser = new Tier(120, Duration.ofMinutes(1));

    /** Authenticated API calls — also keyed by IP (backstop; must pass alongside the per-user tier). */
    private Tier apiPerIp = new Tier(300, Duration.ofMinutes(1));

    /**
     * Redeeming a group invite code — keyed by user id, on top of the api tiers. Invite codes are
     * only 8 characters, so this keeps guessing one impractical.
     */
    private Tier join = new Tier(10, Duration.ofHours(1));

    /**
     * Asking for a signed upload - keyed by user id, on top of the api tiers. Cheap for us and
     * expensive in bucket bytes, so the quota is on minting signatures, not on using them.
     */
    private Tier upload = new Tier(20, Duration.ofHours(1));

    /**
     * The notification badge - keyed by user id, on top of the api tiers. A client polls this one
     * on a timer rather than when somebody clicks, so it is sized to a cadence: enough for a poll
     * every few seconds with headroom, and far short of what would make it a cheap way to hammer
     * the api tier for everybody sharing an address.
     */
    private Tier notificationSummary = new Tier(30, Duration.ofMinutes(1));

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Tier {
        private int capacity;
        private Duration refillPeriod;
    }
}
