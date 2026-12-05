package com.ambutrack.api.api.ambulance;

import com.ambutrack.common.LocationPing;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.ambutrack.api.infra.ambulance.KafkaPingPublisher;
@RestController
@RequestMapping("/v1/ambulances")
public class AmbulancePingController {
    private static final int MAX_BATCH_SIZE = 50;
    private static final Duration MAX_FUTURE_TIMESTAMP = Duration.ofSeconds(30);

    private final KafkaPingPublisher pingPublisher;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    public AmbulancePingController(
            KafkaPingPublisher pingPublisher,
            ObjectMapper objectMapper,
            Clock clock,
            MeterRegistry meterRegistry) {
        this.pingPublisher = pingPublisher;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
    }

    @PostMapping("/{id}/pings")
    @PreAuthorize("@ambulanceAccess.canAccess(#ambulanceId, authentication)")
    public ResponseEntity<PingBatchResponse> ingest(
            @PathVariable("id") UUID ambulanceId, @RequestBody JsonNode body) {
        if (body == null || !body.isArray()) {
            throw new IllegalArgumentException("Ping request must be a JSON array");
        }
        if (body.size() > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("Ping batch cannot exceed 50 items");
        }

        int accepted = 0;
        List<RejectedPing> rejected = new ArrayList<>();
        for (int index = 0; index < body.size(); index++) {
            PingRequest request;
            try {
                request = objectMapper.treeToValue(body.get(index), PingRequest.class);
            } catch (JsonProcessingException exception) {
                reject(rejected, index, "invalid_format");
                continue;
            }

            String validationError = validate(request);
            if (validationError != null) {
                reject(rejected, index, validationError);
                continue;
            }
            pingPublisher.publish(new LocationPing(
                    ambulanceId,
                    request.lat(),
                    request.lon(),
                    request.speedKmh(),
                    request.heading() == null ? 0 : request.heading(),
                    request.timestamp()));
            meterRegistry.counter("ping_accepted_total").increment();
            accepted++;
        }
        return ResponseEntity.accepted().body(new PingBatchResponse(accepted, List.copyOf(rejected)));
    }

    private String validate(PingRequest ping) {
        if (ping.lat() == null || !Double.isFinite(ping.lat())
                || ping.lat() < -90 || ping.lat() > 90) {
            return "invalid_latitude";
        }
        if (ping.lon() == null || !Double.isFinite(ping.lon())
                || ping.lon() < -180 || ping.lon() > 180) {
            return "invalid_longitude";
        }
        if (ping.speedKmh() == null || !Double.isFinite(ping.speedKmh())
                || ping.speedKmh() < 0 || ping.speedKmh() > 200) {
            return "invalid_speed";
        }
        if (ping.timestamp() == null) {
            return "missing_timestamp";
        }
        if (ping.timestamp().isAfter(clock.instant().plus(MAX_FUTURE_TIMESTAMP))) {
            return "future_timestamp";
        }
        return null;
    }

    private void reject(List<RejectedPing> rejected, int index, String reason) {
        rejected.add(new RejectedPing(index, reason));
        meterRegistry.counter("ping_rejected_total", "reason", reason).increment();
    }
}
