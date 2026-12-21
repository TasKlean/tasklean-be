package com.tasklean.api.domain.pushsubscription;

import com.tasklean.api.auth.jwt.AuthPrincipal;
import com.tasklean.api.auth.jwt.JwtService;
import com.tasklean.api.domain.user.UserRole;
import com.tasklean.api.security.MethodSecuritySliceConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies the @PreAuthorize wiring on {@link PushController}: the VAPID key is served to a signed-in
 * caller only, adding no public route to the application.
 */
@WebMvcTest(PushController.class)
@Import(MethodSecuritySliceConfig.class)
// The controller takes the key as a constructor @Value, so the slice has to supply one.
@TestPropertySource(properties = "push.vapid.public-key=BTestPublicKeyForTheSliceOnly")
class PushControllerSecurityTest {

    @Autowired
    private MockMvc mockMvc;

    // Pulled into the slice by the @Component JWT filter; mocked so the context builds.
    @MockitoBean
    private JwtService jwtService;

    private RequestPostProcessor as(Long userId) {
        AuthPrincipal principal = new AuthPrincipal(userId, "usr-" + userId, "user@example.com", UserRole.USER);
        return authentication(new UsernamePasswordAuthenticationToken(
                principal, null, List.of(new SimpleGrantedAuthority("ROLE_USER"))));
    }

    @Test
    void getVapidPublicKey_unauthenticated_denied() throws Exception {
        // The key is not a secret, but subscribing needs a session anyway: keeping the endpoint
        // authenticated means no entry in the SecurityConfig whitelist to get wrong later.
        mockMvc.perform(get("/api/push/vapid-key"))
                .andExpect(status().is4xxClientError());
    }

    @Test
    void getVapidPublicKey_authenticated_servesTheConfiguredKey() throws Exception {
        // An absent property would resolve to an empty string and every push would fail with
        // nothing to point at, so the value matters as much as the 200.
        mockMvc.perform(get("/api/push/vapid-key").with(as(7L)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.publicKey").value("BTestPublicKeyForTheSliceOnly"));
    }
}
