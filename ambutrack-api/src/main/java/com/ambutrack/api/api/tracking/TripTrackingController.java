package com.ambutrack.api.api.tracking;

import com.ambutrack.api.domain.TripStatus;
import com.ambutrack.api.api.security.AmbulanceAccess;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.ambutrack.api.infra.tracking.SseBroadcaster;
import com.ambutrack.api.infra.tracking.TripTrackingService;
@RestController
public class TripTrackingController {
    private final TripTrackingService trackingService;
    private final SseBroadcaster sseBroadcaster;

    public TripTrackingController(
            TripTrackingService trackingService, SseBroadcaster sseBroadcaster) {
        this.trackingService = trackingService;
        this.sseBroadcaster = sseBroadcaster;
    }

    @GetMapping(path = "/v1/trips/{tripId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @PathVariable UUID tripId, @RequestParam("token") String token) {
        return sseBroadcaster.open(tripId, token);
    }

    @GetMapping("/v1/fleet")
    @PreAuthorize("hasRole('DISPATCHER')")
    public List<TripTrackingService.FleetPosition> fleet(@RequestParam String bbox) {
        String[] parts = bbox.split(",", -1);
        if (parts.length != 4) {
            throw new IllegalArgumentException("bbox must contain minLon,minLat,maxLon,maxLat");
        }
        return trackingService.fleet(new TripTrackingService.BoundingBox(
                Double.parseDouble(parts[0]),
                Double.parseDouble(parts[1]),
                Double.parseDouble(parts[2]),
                Double.parseDouble(parts[3])));
    }

    @GetMapping("/v1/trips")
    @PreAuthorize("hasRole('DISPATCHER')")
    public List<TripTrackingService.TripSummary> trips(
            @RequestParam(required = false) TripStatus status) {
        return trackingService.trips(status);
    }

    @PostMapping("/v1/trips/{tripId}/status")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<Void> changeStatus(
            @PathVariable UUID tripId,
            @Valid @RequestBody StatusRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        trackingService.changeStatus(
                tripId, AmbulanceAccess.ambulanceId(jwt), request.status());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/v1/trips/{tripId}/timeline")
    @PreAuthorize("hasRole('DISPATCHER')")
    public List<TripTrackingService.TimelineEntry> timeline(@PathVariable UUID tripId) {
        return trackingService.timeline(tripId);
    }

    @GetMapping("/v1/trips/{tripId}/track")
    @PreAuthorize("hasRole('DISPATCHER')")
    public List<TripTrackingService.TrackPoint> track(@PathVariable UUID tripId) {
        return trackingService.track(tripId);
    }

    public record StatusRequest(@NotNull TripStatus status) {
    }
}
