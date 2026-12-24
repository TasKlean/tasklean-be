package com.tasklean.api.security.ratelimit;

import com.tasklean.api.auth.jwt.AuthPrincipal;
import com.tasklean.api.common.web.ClientIpResolver;
import com.tasklean.api.domain.user.UserRole;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.IOException;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class RateLimitFilterTest {

    private static final String SECRET = "dGVzdC1ob3Atc2VjcmV0LTMyLWJ5dGVzLWxvbmc9";

    private RateLimitProperties props;
    private RateLimitFilter filter;
    private FilterChain chain;

    @BeforeEach
    void setUp() {
        props = new RateLimitProperties();
        filter = new RateLimitFilter(props, new CaffeineBucketRegistry(), new ClientIpResolver(SECRET));
        chain = mock(FilterChain.class);
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private MockHttpServletRequest request(String uri) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRequestURI(uri);
        r.setRemoteAddr("1.2.3.4");
        return r;
    }

    private void authenticate(long userId) {
        AuthPrincipal principal = new AuthPrincipal(userId, "usr", "u@example.com", UserRole.USER);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null));
    }

    private MockHttpServletResponse run(String uri) throws ServletException, IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilterInternal(request(uri), response, chain);
        return response;
    }

    private RateLimitProperties.Tier tier(int capacity) {
        return new RateLimitProperties.Tier(capacity, Duration.ofMinutes(1));
    }

    private MockHttpServletResponse runAs(String uri, String deviceIp, boolean withSecret)
            throws ServletException, IOException {
        MockHttpServletRequest r = request(uri);
        if (withSecret) {
            r.addHeader(ClientIpResolver.HOP_SECRET_HEADER, SECRET);
        }
        r.addHeader(ClientIpResolver.DEVICE_IP_HEADER, deviceIp);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilterInternal(r, response, chain);
        return response;
    }

    // --- per-IP keying: which address the bucket counts against ---

    @Test
    void forgedDeviceIp_withoutHopSecret_doesNotEscapeTheBucket() throws Exception {
        props.setAuth(tier(1));

        runAs("/api/auth/login", "203.0.113.1", false);
        MockHttpServletResponse response = runAs("/api/auth/login", "203.0.113.2", false);

        // Rotating the header must not mint a fresh quota, or the limit is no limit at all.
        assertThat(response.getStatus()).isEqualTo(429);
        verify(chain, times(1)).doFilter(any(), any());
    }

    @Test
    void trustedHop_differentUsers_getSeparateBuckets() throws Exception {
        props.setAuth(tier(1));

        runAs("/api/auth/login", "203.0.113.1", true);
        MockHttpServletResponse response = runAs("/api/auth/login", "203.0.113.2", true);

        // Two users behind one Cloudflare edge must not spend each other's quota.
        assertThat(response.getStatus()).isEqualTo(200);
        verify(chain, times(2)).doFilter(any(), any());
    }

    @Test
    void trustedHop_oneUserRotatingWithinAnIpv6Prefix_sharesOneBucket() throws Exception {
        props.setAuth(tier(1));

        runAs("/api/auth/login", "2001:db8::1", true);
        MockHttpServletResponse response = runAs("/api/auth/login", "2001:db8::ffff", true);

        assertThat(response.getStatus()).isEqualTo(429);
        verify(chain, times(1)).doFilter(any(), any());
    }

    // --- unauthenticated (per-IP) ---

    @Test
    void authEndpoint_withinLimit_passesThrough() throws Exception {
        props.setAuth(tier(2));

        MockHttpServletResponse response = run("/api/auth/login");

        assertThat(response.getStatus()).isEqualTo(200);
        verify(chain).doFilter(any(), any());
    }

    @Test
    void authEndpoint_overLimit_returns429() throws Exception {
        props.setAuth(tier(1));

        run("/api/auth/login");                             // consumes the only token
        MockHttpServletResponse response = run("/api/auth/login");   // exhausted

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isNotNull();
        assertThat(response.getContentAsString()).contains("Too many requests");
        verify(chain, times(1)).doFilter(any(), any());     // only the first request passed
    }

    @Test
    void twoFactorVerify_overLimit_returns429WithoutTouchingTheAuthTier() throws Exception {
        props.setTwoFactor(tier(1));
        props.setAuth(tier(100));

        run("/api/auth/2fa/verify");
        MockHttpServletResponse response = run("/api/auth/2fa/verify");

        assertThat(response.getStatus()).isEqualTo(429);
        verify(chain, times(1)).doFilter(any(), any());
    }

    @Test
    void twoFactorLimit_doesNotApplyToOtherAuthEndpoints() throws Exception {
        props.setTwoFactor(tier(1));
        props.setAuth(tier(5));

        run("/api/auth/2fa/verify");                        // exhausts the two-factor tier
        MockHttpServletResponse response = run("/api/auth/login");

        assertThat(response.getStatus()).isEqualTo(200);
    }

    // --- authenticated (per-user AND per-IP) ---

    @Test
    void authenticated_withinBothLimits_passes() throws Exception {
        authenticate(1L);
        props.setApiPerUser(tier(5));
        props.setApiPerIp(tier(5));

        MockHttpServletResponse response = run("/api/tasks");

        assertThat(response.getStatus()).isEqualTo(200);
        verify(chain).doFilter(any(), any());
    }

    @Test
    void authenticated_overUserLimit_returns429() throws Exception {
        authenticate(1L);
        props.setApiPerUser(tier(1));
        props.setApiPerIp(tier(100));

        run("/api/tasks");
        MockHttpServletResponse response = run("/api/tasks");

        assertThat(response.getStatus()).isEqualTo(429);
    }

    @Test
    void authenticated_overIpLimit_returns429() throws Exception {
        authenticate(1L);
        props.setApiPerUser(tier(100));
        props.setApiPerIp(tier(1));

        run("/api/tasks");
        MockHttpServletResponse response = run("/api/tasks");

        assertThat(response.getStatus()).isEqualTo(429);
    }

    // --- invite-code redemption (tighter tier on top of the api tiers) ---

    @Test
    void joinEndpoint_overJoinLimit_returns429() throws Exception {
        authenticate(1L);
        props.setApiPerUser(tier(100));
        props.setApiPerIp(tier(100));
        props.setJoin(tier(1));

        run("/api/groups/join");
        MockHttpServletResponse response = run("/api/groups/join");

        // The api tiers still had room — the join tier is what stopped the guessing.
        assertThat(response.getStatus()).isEqualTo(429);
        verify(chain, times(1)).doFilter(any(), any());
    }

    @Test
    void joinLimit_doesNotApplyToOtherEndpoints() throws Exception {
        authenticate(1L);
        props.setApiPerUser(tier(100));
        props.setApiPerIp(tier(100));
        props.setJoin(tier(1));

        run("/api/groups/join");                                  // exhausts the join tier
        MockHttpServletResponse response = run("/api/groups/mine");

        assertThat(response.getStatus()).isEqualTo(200);
    }

    // --- the notification badge (polled rather than clicked) ---

    @Test
    void notificationSummary_overItsOwnTier_returns429() throws Exception {
        authenticate(1L);
        props.setApiPerUser(tier(100));
        props.setApiPerIp(tier(100));
        props.setNotificationSummary(tier(1));

        run("/api/notifications/summary");
        MockHttpServletResponse response = run("/api/notifications/summary");

        // The api tiers still had room - the poll has a quota of its own so a client on a timer
        // cannot spend what a whole screen's worth of reads also needs.
        assertThat(response.getStatus()).isEqualTo(429);
        verify(chain, times(1)).doFilter(any(), any());
    }

    @Test
    void notificationSummaryLimit_doesNotApplyToTheList() throws Exception {
        authenticate(1L);
        props.setApiPerUser(tier(100));
        props.setApiPerIp(tier(100));
        props.setNotificationSummary(tier(1));

        run("/api/notifications/summary");                        // exhausts the poll tier
        MockHttpServletResponse response = run("/api/notifications");

        assertThat(response.getStatus()).isEqualTo(200);
    }

    // --- nudging: the only tier keyed on part of the path ---

    private void onlyNudgeTiersBite() {
        authenticate(1L);
        props.setApiPerUser(tier(100));
        props.setApiPerIp(tier(100));
    }

    @Test
    void nudge_twiceOnTheSameTask_returns429() throws Exception {
        onlyNudgeTiersBite();

        run("/api/tasks/tsk-1/nudge");
        MockHttpServletResponse response = run("/api/tasks/tsk-1/nudge");

        // The cooldown itself, at its default capacity of one: a nudge is a signal, not a way
        // to keep somebody's phone buzzing.
        assertThat(response.getStatus()).isEqualTo(429);
        verify(chain, times(1)).doFilter(any(), any());
    }

    @Test
    void nudgeCooldown_doesNotReachAnotherTask() throws Exception {
        onlyNudgeTiersBite();

        run("/api/tasks/tsk-1/nudge");
        MockHttpServletResponse response = run("/api/tasks/tsk-2/nudge");

        // The key carries the task, so nudging about the bins does not silence the dishes.
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void nudge_pastThePerUserTier_returns429EvenOnAFreshTask() throws Exception {
        onlyNudgeTiersBite();
        props.setNudge(tier(2));

        run("/api/tasks/tsk-1/nudge");
        run("/api/tasks/tsk-2/nudge");
        MockHttpServletResponse response = run("/api/tasks/tsk-3/nudge");

        // Per task alone bounds nothing: a group with fifty tasks would be fifty nudges at one
        // member, each one past a cooldown of its own.
        assertThat(response.getStatus()).isEqualTo(429);
    }

    @Test
    void nudgeLimit_doesNotApplyToTheTaskItself() throws Exception {
        onlyNudgeTiersBite();

        // Exhausts the cooldown, so the next line proves the task's own reads are
        // untouched by it.
        run("/api/tasks/tsk-1/nudge");
        MockHttpServletResponse response = run("/api/tasks/tsk-1");

        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void nudgeLimit_pathsThatOnlyLookLikeIt_areNotKeyedOnIt() throws Exception {
        onlyNudgeTiersBite();
        props.setNudge(tier(1));

        // Both halves of the match and nothing between them: read as a nudge, this one would
        // index past the end of the path rather than merely mis-key.
        run("/api/tasks/nudge");
        run("/api/tasks/tsk-1/rounds/nudge");
        MockHttpServletResponse response = run("/api/tasks/tsk-1/nudge");

        assertThat(response.getStatus()).isEqualTo(200);
    }

    // --- shouldNotFilter ---

    @Test
    void shouldNotFilter_whenDisabled_returnsTrue() {
        props.setEnabled(false);

        assertThat(filter.shouldNotFilter(request("/api/tasks"))).isTrue();
    }

    @Test
    void shouldNotFilter_actuatorAndError_returnsTrue() {
        assertThat(filter.shouldNotFilter(request("/actuator/health"))).isTrue();
        assertThat(filter.shouldNotFilter(request("/error"))).isTrue();
    }

    @Test
    void shouldNotFilter_apiDocsAndSwaggerUi_returnsTrue() {
        // Developer traffic, not API usage: one Swagger UI page load pulls a dozen assets, which
        // would otherwise drain the per-IP api bucket.
        assertThat(filter.shouldNotFilter(request("/v3/api-docs"))).isTrue();
        assertThat(filter.shouldNotFilter(request("/v3/api-docs/swagger-config"))).isTrue();
        assertThat(filter.shouldNotFilter(request("/swagger-ui/index.html"))).isTrue();
    }

    @Test
    void shouldNotFilter_normalPath_returnsFalse() {
        assertThat(filter.shouldNotFilter(request("/api/tasks"))).isFalse();
    }
}
