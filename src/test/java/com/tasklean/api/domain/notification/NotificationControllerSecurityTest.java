package com.tasklean.api.domain.notification;

import com.tasklean.api.auth.jwt.AuthPrincipal;
import com.tasklean.api.auth.jwt.JwtService;
import com.tasklean.api.domain.notification.dto.NotificationResponse;
import com.tasklean.api.domain.user.UserRole;
import com.tasklean.api.security.MethodSecuritySliceConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies the @PreAuthorize wiring on {@link NotificationController}: every endpoint requires an
 * authenticated caller, and the user acted on comes only from the JWT principal. These endpoints
 * previously took the user as a query parameter with no authorization at all, so the cross-user
 * cases below are the ones that matter.
 */
@WebMvcTest(NotificationController.class)
@Import(MethodSecuritySliceConfig.class)
class NotificationControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private NotificationService notificationService;

    // Pulled into the slice by the @Component JWT filter; mocked so the context builds.
    @MockitoBean
    private JwtService jwtService;

    private RequestPostProcessor as(Long userId) {
        AuthPrincipal principal = new AuthPrincipal(userId, "usr-" + userId, "user@example.com", UserRole.USER);
        return authentication(new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private static NotificationResponse response() {
        return NotificationResponse.builder().uid("ntf-1").title("New task assigned")
                .isRead(false).build();
    }

    // --- authentication required on all four ---

    @Test
    void getMyNotifications_unauthenticated_denied() throws Exception {
        mockMvc.perform(get("/api/notifications"))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void getMyUnreadNotifications_unauthenticated_denied() throws Exception {
        mockMvc.perform(get("/api/notifications/unread"))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void getMyUnreadCount_unauthenticated_denied() throws Exception {
        mockMvc.perform(get("/api/notifications/unread/count"))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void markAsRead_unauthenticated_denied() throws Exception {
        mockMvc.perform(patch("/api/notifications/ntf-1/read"))
                .andExpect(status().is4xxClientError());
    }

    // --- the happy paths resolve the caller from the token ---

    @Test
    void getMyNotifications_authenticated_resolvesCallerFromToken() throws Exception {
        when(notificationService.getMyNotifications(1L)).thenReturn(List.of(response()));

        mockMvc.perform(get("/api/notifications").with(as(1L)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].title").value("New task assigned"));

        verify(notificationService).getMyNotifications(1L);
    }

    @Test
    void getMyUnreadNotifications_authenticated_resolvesCallerFromToken() throws Exception {
        when(notificationService.getMyUnreadNotifications(4L)).thenReturn(List.of(response()));

        mockMvc.perform(get("/api/notifications/unread").with(as(4L)))
                .andExpect(status().isOk());

        verify(notificationService).getMyUnreadNotifications(4L);
    }

    @Test
    void getMyUnreadCount_authenticated_resolvesCallerFromToken() throws Exception {
        when(notificationService.getMyUnreadCount(4L)).thenReturn(3L);

        mockMvc.perform(get("/api/notifications/unread/count").with(as(4L)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(3));

        verify(notificationService).getMyUnreadCount(4L);
    }

    @Test
    void markAsRead_authenticated_passesCallerAlongsideTheUid() throws Exception {
        when(notificationService.markAsRead(4L, "ntf-1")).thenReturn(response());

        mockMvc.perform(patch("/api/notifications/ntf-1/read").with(as(4L)))
                .andExpect(status().isOk());

        verify(notificationService).markAsRead(4L, "ntf-1");
    }

    // --- cross-user isolation: the user acted on comes only from the token ---

    @Test
    void getMyNotifications_userIdQueryParam_isIgnored() throws Exception {
        when(notificationService.getMyNotifications(1L)).thenReturn(List.of());

        // The old contract took ?userId=; the parameter is no longer bound, so a caller
        // naming somebody else still reads only their own.
        mockMvc.perform(get("/api/notifications").param("userId", "999").with(as(1L)))
                .andExpect(status().isOk());

        verify(notificationService).getMyNotifications(1L);
        verify(notificationService, never()).getMyNotifications(999L);
    }

    @Test
    void getMyUnreadCount_userIdQueryParam_isIgnored() throws Exception {
        when(notificationService.getMyUnreadCount(1L)).thenReturn(0L);

        mockMvc.perform(get("/api/notifications/unread/count").param("userId", "999").with(as(1L)))
                .andExpect(status().isOk());

        verify(notificationService).getMyUnreadCount(1L);
        verify(notificationService, never()).getMyUnreadCount(999L);
    }

    @Test
    void markAsRead_someoneElsesNotificationUid_stillScopedToTheCaller() throws Exception {
        when(notificationService.markAsRead(eq(1L), anyString())).thenReturn(response());

        // Naming any uid is allowed; the service is handed the caller's own id alongside it and
        // answers 404 when the two do not belong together.
        mockMvc.perform(patch("/api/notifications/ntf-somebody-else/read").with(as(1L)))
                .andExpect(status().isOk());

        verify(notificationService).markAsRead(1L, "ntf-somebody-else");
        verify(notificationService, never()).markAsRead(999L, "ntf-somebody-else");
    }
}
