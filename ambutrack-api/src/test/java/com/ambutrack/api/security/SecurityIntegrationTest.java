package com.ambutrack.api.security;

import com.ambutrack.api.api.security.AmbulanceAccess;
import com.ambutrack.api.api.security.DevTokenController;
import com.ambutrack.api.config.SecurityConfiguration;
import com.ambutrack.api.domain.security.Role;
import com.ambutrack.api.infra.security.JwtTokenService;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;

@WebMvcTest(
        controllers = {SecurityTestController.class, TrackSecurityTestController.class},
        properties = "ambutrack.security.jwt-secret=security-test-key-not-used-outside-tests")
@Import({
    SecurityConfiguration.class,
    JwtTokenService.class,
    AmbulanceAccess.class,
    DevTokenController.class
})
@ActiveProfiles({"dev", "security-test"})
class SecurityIntegrationTest {
    private static final UUID AMBULANCE_ID =
            UUID.fromString("477d5dc8-a880-49ad-9ea1-a25d0b440193");
    private static final UUID OTHER_AMBULANCE_ID =
            UUID.fromString("946b0808-6c47-4e42-92c7-e7c2cf9d166b");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenService tokenService;

    @Test
    void protectedPingRequiresAuthentication() throws Exception {
        mockMvc.perform(post("/v1/ambulances/{id}/pings", AMBULANCE_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[]"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void trackRequiresDispatcherRole() throws Exception {
        mockMvc.perform(get("/v1/trips/{tripId}/track", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/v1/trips/{tripId}/track", UUID.randomUUID())
                        .with(bearerToken(Role.DRIVER, AMBULANCE_ID)))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/v1/trips/{tripId}/track", UUID.randomUUID())
                        .with(bearerToken(Role.DISPATCHER, null)))
                .andExpect(status().isOk());
    }

    @Test
    void dispatcherCannotPostDriverPings() throws Exception {
        mockMvc.perform(post("/v1/ambulances/{id}/pings", AMBULANCE_ID)
                        .with(bearerToken(Role.DISPATCHER, null))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[]"))
                .andExpect(status().isForbidden());
    }

    @Test
    void driverCannotActForAnotherAmbulance() throws Exception {
        mockMvc.perform(post("/v1/ambulances/{id}/pings", OTHER_AMBULANCE_ID)
                        .with(bearerToken(Role.DRIVER, AMBULANCE_ID))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[]"))
                .andExpect(status().isForbidden());
    }

    @Test
    void driverCanActForItsOwnAmbulance() throws Exception {
        mockMvc.perform(post("/v1/ambulances/{id}/pings", AMBULANCE_ID)
                        .with(bearerToken(Role.DRIVER, AMBULANCE_ID))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("[]"))
                .andExpect(status().isAccepted());
    }

    @Test
    void devProfileProvidesTokenEndpoint() throws Exception {
        mockMvc.perform(post("/dev/token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"DISPATCHER\"}"))
                .andExpect(status().isOk());
    }

    private RequestPostProcessor bearerToken(Role role, UUID ambulanceId) {
        String token = tokenService.issue(role, ambulanceId).accessToken();
        return request -> {
            request.addHeader("Authorization", "Bearer " + token);
            return request;
        };
    }
}
