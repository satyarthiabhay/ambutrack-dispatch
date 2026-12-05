package com.ambutrack.api.infra.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import com.ambutrack.api.domain.security.Role;
@Service
public class JwtTokenService {
    private static final Duration TOKEN_LIFETIME = Duration.ofHours(1);

    private final JwtEncoder jwtEncoder;
    private final Clock clock;

    public JwtTokenService(JwtEncoder jwtEncoder, Clock clock) {
        this.jwtEncoder = jwtEncoder;
        this.clock = clock;
    }

    public IssuedToken issue(Role role, UUID ambulanceId) {
        String subject = role == Role.DRIVER && ambulanceId != null
                ? ambulanceId.toString()
                : "dispatcher";
        return issue(role, ambulanceId, subject);
    }

    public IssuedToken issue(Role role, UUID ambulanceId, String subject) {
        if (role == null) {
            throw new IllegalArgumentException("role is required");
        }
        if (subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("subject is required");
        }
        if (role == Role.DRIVER && ambulanceId == null) {
            throw new IllegalArgumentException("ambulanceId is required for DRIVER tokens");
        }

        Instant issuedAt = clock.instant();
        Instant expiresAt = issuedAt.plus(TOKEN_LIFETIME);
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
                .issuer("ambutrack")
                .subject(subject)
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .claim("role", role.name());
        if (role == Role.DRIVER) {
            claims.claim("ambulanceId", ambulanceId.toString());
        }
        String token = jwtEncoder.encode(JwtEncoderParameters.from(
                org.springframework.security.oauth2.jwt.JwsHeader.with(MacAlgorithm.HS256).build(),
                claims.build())).getTokenValue();
        return new IssuedToken(token, expiresAt);
    }

    public record IssuedToken(String accessToken, Instant expiresAt) {
    }
}
