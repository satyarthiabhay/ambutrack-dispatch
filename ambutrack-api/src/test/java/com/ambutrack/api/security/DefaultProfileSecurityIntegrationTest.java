package com.ambutrack.api.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ambutrack.api.api.security.AmbulanceAccess;
import com.ambutrack.api.config.SecurityConfiguration;
import com.ambutrack.api.domain.security.Role;
import com.ambutrack.api.infra.security.JwtTokenService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

@WebMvcTest(
        controllers = DefaultEmergencySecurityTestController.class,
        properties = "ambutrack.security.jwt-secret=security-test-key-not-used-outside-tests")
@Import({SecurityConfiguration.class, JwtTokenService.class, AmbulanceAccess.class})
@ActiveProfiles("security-test")
class DefaultProfileSecurityIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenService tokenService;

    @Test
    void emergencyIntakeRequiresCallerRoleWithoutLocalOrDevProfile() throws Exception {
        mockMvc.perform(post("/v1/emergencies"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/v1/emergencies")
                        .with(bearerToken(Role.DISPATCHER)))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/v1/emergencies")
                        .with(bearerToken(Role.CALLER)))
                .andExpect(status().isCreated());
    }

    private RequestPostProcessor bearerToken(Role role) {
        String token = tokenService.issue(role, null).accessToken();
        return request -> {
            request.addHeader("Authorization", "Bearer " + token);
            return request;
        };
    }
}

@RestController
@RequestMapping("/v1/emergencies")
@Profile("security-test")
class DefaultEmergencySecurityTestController {
    @PostMapping
    ResponseEntity<Void> create() {
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }
}
