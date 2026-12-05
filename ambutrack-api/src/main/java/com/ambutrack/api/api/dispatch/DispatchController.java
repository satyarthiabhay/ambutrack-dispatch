package com.ambutrack.api.api.dispatch;

import com.ambutrack.api.api.security.AmbulanceAccess;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.ambutrack.api.infra.dispatch.DispatchService;
@RestController
public class DispatchController {
    private final DispatchService dispatchService;

    public DispatchController(DispatchService dispatchService) {
        this.dispatchService = dispatchService;
    }

    @GetMapping("/v1/offers/mine")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<OfferResponse> findMyOffer(@AuthenticationPrincipal Jwt jwt) {
        UUID ambulanceId = AmbulanceAccess.ambulanceId(jwt);
        DispatchService.OfferDetails offer = dispatchService.findMyPendingOffer(ambulanceId);
        if (offer == null) {
            return ResponseEntity.noContent().build();
        }
        return ResponseEntity.ok(OfferResponse.from(offer));
    }

    @PostMapping("/v1/offers/{offerId}/accept")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<Void> accept(
            @PathVariable UUID offerId, @AuthenticationPrincipal Jwt jwt) {
        dispatchService.acceptOffer(offerId, AmbulanceAccess.ambulanceId(jwt));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/v1/offers/{offerId}/decline")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<Void> decline(
            @PathVariable UUID offerId, @AuthenticationPrincipal Jwt jwt) {
        dispatchService.declineOffer(offerId, AmbulanceAccess.ambulanceId(jwt));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/v1/trips/{tripId}/cancel")
    @PreAuthorize("hasRole('DISPATCHER')")
    public ResponseEntity<Void> cancel(
            @PathVariable UUID tripId,
            @Valid @RequestBody CancelTripRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        dispatchService.cancelTrip(tripId, request.reason(), jwt.getSubject());
        return ResponseEntity.noContent().build();
    }

    public record OfferResponse(
            UUID offerId, UUID tripId, Pickup pickup, Instant expiresAt) {
        static OfferResponse from(DispatchService.OfferDetails offer) {
            return new OfferResponse(
                    offer.offerId(),
                    offer.tripId(),
                    new Pickup(offer.pickupLat(), offer.pickupLon()),
                    offer.expiresAt());
        }
    }

    public record Pickup(double lat, double lon) {
    }

    public record CancelTripRequest(@NotBlank String reason) {
    }
}
