package com.ambutrack.api.security;

import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/ambulances")
@Profile("security-test")
class SecurityTestController {
    @PostMapping("/{id}/pings")
    @PreAuthorize("@ambulanceAccess.canAccess(#id, authentication)")
    ResponseEntity<Void> postPing(@PathVariable("id") UUID id) {
        return ResponseEntity.accepted().build();
    }
}

@RestController
@RequestMapping("/v1/trips")
@Profile("security-test")
class TrackSecurityTestController {
    @GetMapping("/{tripId}/track")
    @PreAuthorize("hasRole('DISPATCHER')")
    ResponseEntity<Void> getTrack(@PathVariable("tripId") UUID tripId) {
        return ResponseEntity.ok().build();
    }
}
