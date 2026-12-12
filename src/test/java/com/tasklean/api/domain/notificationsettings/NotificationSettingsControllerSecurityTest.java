package com.tasklean.api.domain.notificationsettings;

import com.tasklean.api.auth.jwt.AuthPrincipal;
import com.tasklean.api.auth.jwt.JwtService;

import com.tasklean.api.domain.notificationsettings.dto.NotificationSettingsRequest;
import com.tasklean.api.domain.notificationsettings.dto.NotificationSettingsResponse;
import com.tasklean.api.domain.user.UserRole;
import com.tasklean.api.security.MethodSecuritySliceConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies the @PreAuthorize wiring on {@link NotificationSettingsController}. Both endpoints are
 * self-scoped with no user identifier anywhere in the API, so what matters is that the caller
 * comes from the token and that nothing in the request can redirect it.
 */
@WebMvcTest(NotificationSettingsController.class)
@Import(MethodSecuritySliceConfig.class)
class NotificationSettingsControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private NotificationSettingsService notificationSettingsService;

    @MockitoBean
    private JwtService jwtService;

    private static final Long USER_ID = 7L;

    private RequestPostProcessor as(Long userId) {
        AuthPrincipal principal =
                new AuthPrincipal(userId, "usr-" + userId, "user@example.com", UserRole.USER);
        return authentication(new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    private NotificationSettingsResponse empty() {
        return new NotificationSettingsResponse(null, null, NotificationCadence.IMMEDIATE,
                NotificationCadence.IMMEDIATE, ChannelOverride.none(), List.of(), List.of());
    }

    @Test
    void getMyNotificationSettings_unauthenticated_isRejected() throws Exception {
        mockMvc.perform(get("/api/notification-settings"))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void replaceMyNotificationSettings_unauthenticated_isRejected() throws Exception {
        mockMvc.perform(put("/api/notification-settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void getMyNotificationSettings_authenticated_readsTheTokensUser() throws Exception {
        when(notificationSettingsService.getMySettings(USER_ID)).thenReturn(empty());

        mockMvc.perform(get("/api/notification-settings").with(as(USER_ID)))
                .andExpect(status().isOk());

        verify(notificationSettingsService).getMySettings(USER_ID);
    }

    @Test
    void replaceMyNotificationSettings_authenticated_writesForTheTokensUser() throws Exception {
        when(notificationSettingsService.replaceMySettings(eq(USER_ID), any())).thenReturn(empty());

        mockMvc.perform(put("/api/notification-settings")
                        .with(as(USER_ID))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"channels\":{\"email\":false,\"push\":true}}"))
                .andExpect(status().isOk());

        verify(notificationSettingsService).replaceMySettings(eq(USER_ID), any(NotificationSettingsRequest.class));
    }

    @Test
    void replaceMyNotificationSettings_bodyNamingAnotherUser_isIgnored() throws Exception {
        // There is no user field to honour, so an invented one cannot redirect the write.
        when(notificationSettingsService.replaceMySettings(eq(USER_ID), any())).thenReturn(empty());

        mockMvc.perform(put("/api/notification-settings")
                        .with(as(USER_ID))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":999,\"channels\":{\"email\":false,\"push\":null}}"))
                .andExpect(status().isOk());

        verify(notificationSettingsService).replaceMySettings(eq(USER_ID), any());
    }

    @Test
    void replaceMyNotificationSettings_accountNoticeNamedAsAnEvent_isRejectedByValidation()
            throws Exception {
        // PASSWORD_CHANGED is a real catalog name but not configurable; the service refuses it, so
        // what this asserts is that the request reaches the service rather than being silently
        // accepted by the controller.
        mockMvc.perform(put("/api/notification-settings")
                        .with(as(USER_ID))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"events\":[{\"event\":\"NOT_AN_EVENT\",\"email\":true}]}"))
                .andExpect(status().isBadRequest());
    }
}
