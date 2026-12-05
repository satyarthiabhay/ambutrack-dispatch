package com.ambutrack.api.api.local;

import com.ambutrack.api.domain.security.Role;
import com.ambutrack.api.domain.triage.Capability;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.ambutrack.api.infra.local.LocalAuthService;
@RestController
@Profile("local")
public class LocalAuthController {
    private final LocalAuthService authService;

    public LocalAuthController(LocalAuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/v1/auth/register")
    @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.CREATED)
    public AuthResponse register(@Valid @RequestBody RegisterRequest request) {
        return authService.register(request);
    }

    @PostMapping("/v1/auth/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request);
    }

    public record RegisterRequest(
            @NotBlank @Size(min = 3, max = 32) String username,
            @NotBlank @Size(min = 6, max = 72) String password,
            @NotNull Role role,
            @Size(max = 40) String callSign,
            Capability capability) {
    }

    public record LoginRequest(
            @NotBlank @Size(min = 3, max = 32) String username,
            @NotBlank @Size(min = 6, max = 72) String password,
            Role role) {
    }

    public record AuthResponse(
            String accessToken,
            Instant expiresAt,
            String username,
            Role role,
            UUID ambulanceId,
            String callSign,
            Capability capability) {
    }
}
