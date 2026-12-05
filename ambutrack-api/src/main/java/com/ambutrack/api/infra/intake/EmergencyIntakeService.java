package com.ambutrack.api.infra.intake;

import com.ambutrack.api.api.intake.EmergencyRequest;
import com.ambutrack.api.api.intake.EmergencyResponse;
import com.ambutrack.api.domain.intake.IdempotencyConflictException;
import com.ambutrack.api.domain.intake.TrackingTokenNotFoundException;
import com.ambutrack.api.domain.triage.Capability;
import com.ambutrack.api.domain.triage.Severity;
import com.ambutrack.api.domain.triage.TriageClassifier;
import com.ambutrack.api.domain.triage.TriageInput;
import com.ambutrack.api.domain.triage.TriageResult;
import com.ambutrack.api.infra.dispatch.DispatchService;
import com.ambutrack.api.infra.dispatch.TripEventWriter;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

@Service
public class EmergencyIntakeService {
    private static final Duration TRACKING_TOKEN_LIFETIME = Duration.ofHours(6);
    private static final String DISPATCHING = "DISPATCHING";

    private final JdbcTemplate jdbcTemplate;
    private final TriageClassifier triageClassifier;
    private final TrackingTokenService trackingTokenService;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final MeterRegistry meterRegistry;
    private final DispatchService dispatchService;
    private final TripEventWriter tripEventWriter;

    public EmergencyIntakeService(
            JdbcTemplate jdbcTemplate,
            TriageClassifier triageClassifier,
            TrackingTokenService trackingTokenService,
            ObjectMapper objectMapper,
            Clock clock,
            MeterRegistry meterRegistry,
            DispatchService dispatchService,
            TripEventWriter tripEventWriter) {
        this.jdbcTemplate = jdbcTemplate;
        this.triageClassifier = triageClassifier;
        this.trackingTokenService = trackingTokenService;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
        this.dispatchService = dispatchService;
        this.tripEventWriter = tripEventWriter;
    }

    @Transactional
    public IntakeResult create(String idempotencyKey, EmergencyRequest request) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("Idempotency-Key must not be blank");
        }

        String requestHash = hashRequest(request);
        StoredTrip existingTrip = findTripByIdempotencyKey(idempotencyKey);
        if (existingTrip != null) {
            return replay(existingTrip, requestHash);
        }

        UUID tripId = UUID.randomUUID();
        byte[] rawToken = trackingTokenService.createToken(tripId);
        byte[] tokenHash = trackingTokenService.hash(rawToken);
        TriageResult triageResult = triageClassifier.classify(
                new TriageInput(request.notes(), request.patientCount()));
        Severity severity = resolveSeverity(request.severity(), triageResult.severity());
        if (request.severity() != null && severity.ordinal() > request.severity().ordinal()) {
            meterRegistry.counter("triage_escalations_total").increment();
        }
        Instant now = clock.instant();

        List<UUID> inserted = jdbcTemplate.query(
                """
                INSERT INTO trip (
                    id, status, severity, triage_source, pickup, patient_count,
                    required_capability, notes, tracking_token_hash, token_expires_at,
                    idem_key, request_hash, created_at, updated_at
                )
                VALUES (
                    ?, ?, ?, ?, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, ?,
                    ?, ?, ?, ?, ?, ?, ?, ?
                )
                ON CONFLICT (idem_key) DO NOTHING
                RETURNING id
                """,
                (result, row) -> result.getObject(1, UUID.class),
                tripId,
                DISPATCHING,
                severity.name(),
                triageResult.source(),
                request.lon(),
                request.lat(),
                request.patientCount(),
                request.requiredCapability().name(),
                request.notes(),
                tokenHash,
                Timestamp.from(now.plus(TRACKING_TOKEN_LIFETIME)),
                idempotencyKey,
                requestHash,
                Timestamp.from(now),
                Timestamp.from(now));

        if (inserted.isEmpty()) {
            StoredTrip concurrentTrip = findTripByIdempotencyKey(idempotencyKey);
            if (concurrentTrip == null) {
                throw new IllegalStateException(
                        "Idempotency record disappeared during concurrent request");
            }
            return replay(concurrentTrip, requestHash);
        }

        jdbcTemplate.update(
                """
                INSERT INTO trip_triage (
                    trip_id, source, model, severity, confidence, reason,
                    latency_ms, fallback_reason
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                tripId,
                triageResult.source(),
                triageResult.model(),
                triageResult.severity().name(),
                triageResult.confidence(),
                triageResult.reason(),
                triageResult.latencyMs(),
                triageResult.fallbackReason());

        tripEventWriter.add(
                tripId,
                "STATUS_CHANGED",
                Map.of("from", "REQUESTED", "to", DISPATCHING));
        dispatchService.dispatchNext(tripId);

        return new IntakeResult(
                toResponse(tripId, rawToken, severity, triageResult.source()), false);
    }

    public boolean isValidTrackingToken(UUID tripId, String presentedToken) {
        List<StoredToken> tokens = jdbcTemplate.query(
                """
                SELECT tracking_token_hash, token_expires_at
                FROM trip WHERE id = ?
                """,
                (result, row) -> new StoredToken(
                        result.getBytes("tracking_token_hash"),
                        result.getTimestamp("token_expires_at").toInstant()),
                tripId);
        byte[] storedHash = tokens.isEmpty() ? new byte[32] : tokens.get(0).hash();
        boolean matches = trackingTokenService.matches(presentedToken, storedHash);
        return !tokens.isEmpty()
                && tokens.get(0).expiresAt().isAfter(clock.instant())
                && matches;
    }

    public void requireValidTrackingToken(UUID tripId, String presentedToken) {
        if (!isValidTrackingToken(tripId, presentedToken)) {
            throw new TrackingTokenNotFoundException();
        }
    }

    private EmergencyResponse toResponse(
            UUID tripId, byte[] token, Severity severity, String triageSource) {
        return new EmergencyResponse(
                tripId,
                DISPATCHING,
                trackingTokenService.encode(token),
                severity,
                triageSource,
                null,
                null);
    }

    private String hashRequest(EmergencyRequest request) {
        CanonicalRequest canonical = new CanonicalRequest(
                request.lat(),
                request.lon(),
                request.severity(),
                request.patientCount(),
                request.requiredCapability(),
                request.notes());
        try {
            byte[] bytes = objectMapper.writeValueAsBytes(canonical);
            return java.util.HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (JsonProcessingException | NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Unable to hash emergency request", exception);
        }
    }

    static Severity resolveSeverity(Severity callerSeverity, Severity triageSeverity) {
        return callerSeverity == null
                ? triageSeverity
                : Severity.max(callerSeverity, triageSeverity);
    }

    private StoredTrip findTripByIdempotencyKey(String idempotencyKey) {
        List<StoredTrip> trips = jdbcTemplate.query(
                """
                SELECT id, request_hash, tracking_token_hash, severity, triage_source,
                       token_expires_at
                FROM trip WHERE idem_key = ?
                """,
                (result, row) -> new StoredTrip(
                        result.getObject("id", UUID.class),
                        result.getString("request_hash"),
                        result.getBytes("tracking_token_hash"),
                        Severity.valueOf(result.getString("severity")),
                        result.getString("triage_source"),
                        result.getTimestamp("token_expires_at").toInstant()),
                idempotencyKey);
        return trips.isEmpty() ? null : trips.get(0);
    }

    private IntakeResult replay(StoredTrip existing, String requestHash) {
        if (!existing.requestHash().equals(requestHash)) {
            throw new IdempotencyConflictException();
        }
        if (!existing.tokenExpiresAt().isAfter(clock.instant())) {
            throw new ResponseStatusException(
                    HttpStatus.GONE, "Tracking token has expired for this idempotency key");
        }
        byte[] replayToken = trackingTokenService.createToken(existing.tripId());
        if (!MessageDigest.isEqual(
                existing.trackingTokenHash(), trackingTokenService.hash(replayToken))) {
            throw new IllegalStateException(
                    "Tracking token secret changed since the trip was created");
        }
        return new IntakeResult(toResponse(
                existing.tripId(), replayToken, existing.severity(), existing.triageSource()), true);
    }

    public record IntakeResult(EmergencyResponse response, boolean replay) {
    }

    private record CanonicalRequest(
            Double lat,
            Double lon,
            Severity severity,
            Integer patientCount,
            Capability requiredCapability,
            String notes) {
    }

    private record StoredTrip(
            UUID tripId,
            String requestHash,
            byte[] trackingTokenHash,
            Severity severity,
            String triageSource,
            Instant tokenExpiresAt) {
    }

    private record StoredToken(byte[] hash, Instant expiresAt) {
    }
}
