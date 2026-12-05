package com.ambutrack.api.api.security;

import java.util.Objects;
import java.util.UUID;

import org.springframework.security.core.Authentication;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

@Component("ambulanceAccess")
public class AmbulanceAccess {
    public static UUID ambulanceId(Jwt jwt) {
        String claim = jwt.getClaimAsString("ambulanceId");
        try {
            return UUID.fromString(claim);
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new AccessDeniedException("Driver token has no valid ambulanceId claim");
        }
    }

    public boolean canAccess(UUID ambulanceId, Authentication authentication) {
        if (ambulanceId == null
                || !(authentication instanceof JwtAuthenticationToken jwtAuthentication)
                || !authentication.getAuthorities().stream()
                        .anyMatch(authority -> authority.getAuthority().equals("ROLE_DRIVER"))) {
            return false;
        }

        String claim = jwtAuthentication.getToken().getClaimAsString("ambulanceId");
        return Objects.equals(ambulanceId.toString(), claim);
    }
}
