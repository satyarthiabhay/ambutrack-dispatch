package com.ambutrack.api.api.security;

import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.ambutrack.api.domain.security.Role;
import com.ambutrack.api.infra.security.JwtTokenService;
@RestController
@RequestMapping("/dev")
@Profile("dev")
public class DevTokenController {
    private final JwtTokenService tokenService;

    public DevTokenController(JwtTokenService tokenService) {
        this.tokenService = tokenService;
    }

    @PostMapping("/token")
    public TokenResponse issueToken(@RequestBody TokenRequest request) {
        if (request.role() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "role is required");
        }
        if (request.role() == Role.DRIVER && request.ambulanceId() == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "ambulanceId is required for DRIVER tokens");
        }

        JwtTokenService.IssuedToken token =
                tokenService.issue(request.role(), request.ambulanceId());
        return new TokenResponse(token.accessToken(), "Bearer", token.expiresAt());
    }

    public record TokenRequest(Role role, UUID ambulanceId) {
    }

    public record TokenResponse(String accessToken, String tokenType, java.time.Instant expiresAt) {
    }
}
