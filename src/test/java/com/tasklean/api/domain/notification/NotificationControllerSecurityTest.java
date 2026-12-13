package com.tasklean.api.domain.notification;

import com.tasklean.api.auth.jwt.AuthPrincipal;
import com.tasklean.api.auth.jwt.JwtService;
import com.tasklean.api.domain.device.DevicePresence;
import com.tasklean.api.domain.notification.dto.NotificationPage;
import com.tasklean.api.domain.notification.dto.NotificationQueryRequest;
import com.tasklean.api.domain.notification.dto.NotificationResponse;
import com.tasklean.api.domain.notification.dto.NotificationSummaryResponse;
import com.tasklean.api.domain.user.UserRole;
import com.tasklean.api.security.MethodSecuritySliceConfig;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies the @PreAuthorize wiring on {@link NotificationController}: every endpoint requires an
 * authenticated caller, and the user acted on comes only from the JWT principal. These endpoints
 * once took the user as a query parameter with no authorization at all, so the cross-user cases
 * below are the ones that matter.
 */
@WebMvcTest(NotificationController.class)
@Import(MethodSecuritySliceConfig.class)
class NotificationControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    private static final LocalDateTime FIXED_MOMENT =
            LocalDateTime.of(2026, 1, 1, 9, 0);

    @MockitoBean
    private NotificationService notificationService;

    @MockitoBean
    private DevicePresence devicePresence;

    // Pulled into the slice by the @Component JWT filter; mocked so the context builds.
    @MockitoBean
    private JwtService jwtService;

    private RequestPostProcessor as(Long userId) {
        AuthPrincipal principal = new AuthPrincipal(userId, "usr-" + userId, "user@example.com", UserRole.USER);
        return authentication(new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private static NotificationPage page() {
        return NotificationPage.builder()
                .items(List.of(NotificationResponse.builder().uid("ntf-1").event("TASK_ASSIGNED")
                        .isRead(false).build()))
                .unread(1)
                .build();
    }

    @Test
    void getMySummary_unauthenticated_isRejected() throws Exception {
        mockMvc.perform(get("/api/notifications/summary"))
                .andExpect(status().is4xxClientError());
        verify(notificationService, never()).getMySummary(anyLong());
    }

    @Test
    void getMySummary_signedIn_readsOnlyTheCallersOwn() throws Exception {
        when(notificationService.getMySummary(7L))
                .thenReturn(new NotificationSummaryResponse(3, FIXED_MOMENT, "https://x/settings"));

        mockMvc.perform(get("/api/notifications/summary").with(as(7L)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unread").value(3));

        verify(notificationService).getMySummary(7L);
    }

    @Test
    void getMySummary_signedIn_marksTheCallersDevicePresent() throws Exception {
        when(notificationService.getMySummary(anyLong()))
                .thenReturn(new NotificationSummaryResponse(0, null, "https://x/settings"));

        mockMvc.perform(get("/api/notifications/summary").with(as(7L)));

        // The poll is the presence signal, so it has to reach the device that made it.
        verify(devicePresence).seen(7L);
    }

    @Test
    void getMyNotifications_unauthenticated_isRejected() throws Exception {
        mockMvc.perform(get("/api/notifications"))
                .andExpect(status().is4xxClientError());
        verify(notificationService, never()).getMyNotifications(anyLong(), any());
    }

    @Test
    void getMyNotifications_signedIn_readsOnlyTheCallersOwn() throws Exception {
        when(notificationService.getMyNotifications(eq(7L), any())).thenReturn(page());

        mockMvc.perform(get("/api/notifications").with(as(7L)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].uid").value("ntf-1"));

        verify(notificationService).getMyNotifications(eq(7L), any());
    }

    @Test
    void getMyNotifications_userIdInTheQuery_isIgnored() throws Exception {
        when(notificationService.getMyNotifications(eq(7L), any())).thenReturn(page());

        // The parameter the endpoint used to take. It must not be bound to anything.
        mockMvc.perform(get("/api/notifications").param("userId", "999").with(as(7L)))
                .andExpect(status().isOk());

        verify(notificationService).getMyNotifications(eq(7L), any());
        verify(notificationService, never()).getMyNotifications(eq(999L), any());
    }

    @Test
    void getMyNotifications_cursorAndFilter_reachTheService() throws Exception {
        when(notificationService.getMyNotifications(eq(7L), any())).thenReturn(page());

        mockMvc.perform(get("/api/notifications")
                        .param("cursor", "page-2").param("unreadOnly", "true").param("limit", "5")
                        .with(as(7L)))
                .andExpect(status().isOk());

        ArgumentCaptor<NotificationQueryRequest> query =
                ArgumentCaptor.forClass(NotificationQueryRequest.class);
        verify(notificationService).getMyNotifications(eq(7L), query.capture());
        assertThat(query.getValue().getCursor()).isEqualTo("page-2");
        assertThat(query.getValue().getUnreadOnly()).isTrue();
        assertThat(query.getValue().getLimit()).isEqualTo(5);
    }

    @Test
    void getMyNotifications_absurdPageSize_isRefusedBeforeAnyQuery() throws Exception {
        mockMvc.perform(get("/api/notifications").param("limit", "5000").with(as(7L)))
                .andExpect(status().isBadRequest());
        verify(notificationService, never()).getMyNotifications(anyLong(), any());
    }

    @Test
    void markAsRead_unauthenticated_isRejected() throws Exception {
        mockMvc.perform(patch("/api/notifications/ntf-1/read"))
                .andExpect(status().is4xxClientError());
        verify(notificationService, never()).markAsRead(anyLong(), anyString());
    }

    @Test
    void markAsRead_signedIn_passesTheCallersIdAlongsideTheUid() throws Exception {
        when(notificationService.markAsRead(7L, "ntf-1"))
                .thenReturn(NotificationResponse.builder().uid("ntf-1").isRead(true).build());

        mockMvc.perform(patch("/api/notifications/ntf-1/read").with(as(7L)))
                .andExpect(status().isOk());

        // Ownership lives in the service's finder, so the caller's id has to get there.
        verify(notificationService).markAsRead(7L, "ntf-1");
    }

    @Test
    void markAsRead_somebodyElsesNotification_isScopedToTheCaller() throws Exception {
        when(notificationService.markAsRead(eq(7L), anyString()))
                .thenReturn(NotificationResponse.builder().uid("ntf-other").build());

        mockMvc.perform(patch("/api/notifications/ntf-other/read").with(as(7L)));

        // The uid is a foreign one; what matters is that it is looked up as the caller's.
        verify(notificationService).markAsRead(7L, "ntf-other");
        verify(notificationService, never()).markAsRead(eq(999L), anyString());
    }

    @Test
    void markAllAsRead_unauthenticated_isRejected() throws Exception {
        mockMvc.perform(post("/api/notifications/read-all"))
                .andExpect(status().is4xxClientError());
        verify(notificationService, never()).markAllAsRead(anyLong());
    }

    @Test
    void markAllAsRead_signedIn_clearsOnlyTheCallersOwn() throws Exception {
        when(notificationService.markAllAsRead(7L)).thenReturn(4L);

        mockMvc.perform(post("/api/notifications/read-all").with(as(7L)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(4));

        verify(notificationService).markAllAsRead(7L);
    }
}
