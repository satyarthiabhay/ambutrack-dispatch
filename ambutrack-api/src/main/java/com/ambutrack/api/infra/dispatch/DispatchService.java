package com.ambutrack.api.infra.dispatch;

import com.ambutrack.api.domain.dispatch.DispatchCandidate;
import com.ambutrack.api.domain.dispatch.DispatchRanker;
import com.ambutrack.api.domain.TripStateMachine;
import com.ambutrack.api.domain.TripStatus;
import com.ambutrack.api.domain.triage.Capability;
import com.ambutrack.api.domain.triage.Severity;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoLocation;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class DispatchService {
    private static final String GEO_KEY = "amb:geo";
    private static final Duration MAX_LOCATION_AGE = Duration.ofSeconds(30);

    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;
    private final Clock clock;
    private final Duration offerTimeout;
    private final DispatchRanker ranker;
    private final TripEventWriter eventWriter;
    private final ObjectMapper objectMapper;
    private final TripStateMachine stateMachine;
    private final MeterRegistry meterRegistry;

    public DispatchService(
            JdbcTemplate jdbcTemplate,
            StringRedisTemplate redisTemplate,
            Clock clock,
            DispatchRanker ranker,
            TripEventWriter eventWriter,
            ObjectMapper objectMapper,
            MeterRegistry meterRegistry,
            @Value("${ambutrack.dispatch.offer-timeout-seconds:20}") long offerTimeoutSeconds) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
        this.clock = clock;
        this.offerTimeout = Duration.ofSeconds(offerTimeoutSeconds);
        this.ranker = ranker;
        this.eventWriter = eventWriter;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
        this.stateMachine = new TripStateMachine(clock);
        if (offerTimeoutSeconds < 1) {
            throw new IllegalArgumentException("Offer timeout must be positive");
        }

    }

    @Transactional
    public OfferDetails dispatchNext(UUID tripId) {
        long start = System.nanoTime();
        try {
            return dispatchNextInternal(tripId);
        } finally {
            meterRegistry.timer("dispatch_latency")
                    .record(System.nanoTime() - start, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    private OfferDetails dispatchNextInternal(UUID tripId) {
        lockTrip(tripId);
        TripContext trip = findTrip(tripId);
        if (trip.status() != TripStatus.DISPATCHING) {
            return null;
        }
        if (hasPendingOffer(tripId)) {
            return null;
        }

        List<DispatchCandidate> candidates = findCandidates(trip, 10);
        if (candidates.isEmpty()) {
            candidates = findCandidates(trip, 25);
        }
        List<DispatchCandidate> ranked = ranker.rank(
                trip.pickupLat(),
                trip.pickupLon(),
                trip.severity(),
                trip.requiredCapability(),
                candidates);

        for (DispatchCandidate candidate : ranked) {
            if (hasPreviouslyOffered(tripId, candidate.ambulanceId())) {
                continue;
            }
            int claimed = jdbcTemplate.update(
                    """
                    UPDATE ambulance
                    SET status = 'OFFERED', version = version + 1
                    WHERE id = ? AND status = 'AVAILABLE'
                    """,
                    candidate.ambulanceId());
            if (claimed != 1) {
                continue;
            }

            UUID offerId = UUID.randomUUID();
            Instant offeredAt = clock.instant();
            Instant expiresAt = offeredAt.plus(offerTimeout);
            int etaSeconds = (int) Math.round(ranker.etaSeconds(
                    trip.pickupLat(),
                    trip.pickupLon(),
                    trip.severity(),
                    trip.requiredCapability(),
                    candidate));
            jdbcTemplate.update(
                    """
                    INSERT INTO offer (id, trip_id, ambulance_id, status, offered_at, expires_at)
                    VALUES (?, ?, ?, 'PENDING', ?, ?)
                    """,
                    offerId,
                    tripId,
                    candidate.ambulanceId(),
                    java.sql.Timestamp.from(offeredAt),
                    java.sql.Timestamp.from(expiresAt));
            eventWriter.add(
                    tripId,
                    "ETA_UPDATED",
                    Map.of("ambulanceId", candidate.ambulanceId(), "etaSeconds", etaSeconds));
            eventWriter.add(
                    tripId,
                    "OFFER_CREATED",
                    Map.of(
                            "offerId", offerId,
                            "ambulanceId", candidate.ambulanceId(),
                            "expiresAt", expiresAt));
            meterRegistry.counter("dispatch_offers_total").increment();
            return new OfferDetails(
                    offerId,
                    tripId,
                    candidate.ambulanceId(),
                    trip.pickupLat(),
                    trip.pickupLon(),
                    expiresAt);
        }
        return null;
    }

    @Transactional
    public void acceptOffer(UUID offerId, UUID driverAmbulanceId) {
        OfferRecord offer = findOffer(offerId);
        requireOwner(offer, driverAmbulanceId);
        Instant now = clock.instant();
        if (!offer.status().equals("PENDING") || !offer.expiresAt().isAfter(now)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Offer is no longer active");
        }

        TripContext trip = findTrip(offer.tripId());
        stateMachine.transition(trip.status(), TripStatus.ASSIGNED);
        if (jdbcTemplate.update(
                        """
                        UPDATE offer SET status = 'ACCEPTED'
                        WHERE id = ? AND status = 'PENDING' AND expires_at > ?
                        """,
                        offerId,
                        java.sql.Timestamp.from(now))
                != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Offer is no longer active");
        }
        if (jdbcTemplate.update(
                        """
                        UPDATE ambulance SET status = 'ASSIGNED', version = version + 1
                        WHERE id = ? AND status = 'OFFERED'
                        """,
                        offer.ambulanceId())
                != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Ambulance is no longer offered");
        }
        if (jdbcTemplate.update(
                        """
                        UPDATE trip SET status = 'ASSIGNED', ambulance_id = ?, updated_at = ?
                        WHERE id = ? AND status = 'DISPATCHING'
                        """,
                        offer.ambulanceId(),
                        java.sql.Timestamp.from(now),
                        offer.tripId())
                != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Trip is no longer dispatching");
        }
        eventWriter.add(
                offer.tripId(),
                "OFFER_ACCEPTED",
                Map.of("offerId", offerId, "ambulanceId", offer.ambulanceId()));
        eventWriter.add(
                offer.tripId(),
                "STATUS_CHANGED",
                Map.of("from", trip.status(), "to", TripStatus.ASSIGNED));
        recordOffersPerTrip(offer.tripId());
    }

    @Transactional
    public void declineOffer(UUID offerId, UUID driverAmbulanceId) {
        OfferRecord offer = findOffer(offerId);
        requireOwner(offer, driverAmbulanceId);
        Instant now = clock.instant();
        if (!offer.status().equals("PENDING") || !offer.expiresAt().isAfter(now)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Offer is no longer active");
        }
        if (jdbcTemplate.update(
                        "UPDATE offer SET status = 'DECLINED' WHERE id = ? AND status = 'PENDING'",
                        offerId)
                != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Offer is no longer active");
        }
        releaseAmbulance(offer.ambulanceId(), "OFFERED");
        eventWriter.add(
                offer.tripId(),
                "OFFER_DECLINED",
                Map.of("offerId", offerId, "ambulanceId", offer.ambulanceId()));
        advanceOrEscalate(offer.tripId());
    }

    @Transactional
    public int expirePendingOffers() {
        Instant now = clock.instant();
        List<OfferRecord> expired = jdbcTemplate.query(
                """
                SELECT id, trip_id, ambulance_id, status, expires_at
                FROM offer
                WHERE status = 'PENDING' AND expires_at <= ?
                ORDER BY expires_at
                FOR UPDATE SKIP LOCKED
                """,
                (result, row) -> new OfferRecord(
                        result.getObject("id", UUID.class),
                        result.getObject("trip_id", UUID.class),
                        result.getObject("ambulance_id", UUID.class),
                        result.getString("status"),
                        result.getTimestamp("expires_at").toInstant()),
                java.sql.Timestamp.from(now));

        for (OfferRecord offer : expired) {
            if (jdbcTemplate.update(
                            "UPDATE offer SET status = 'EXPIRED' WHERE id = ? AND status = 'PENDING'",
                            offer.offerId())
                    != 1) {
                continue;
            }
            releaseAmbulance(offer.ambulanceId(), "OFFERED");
            eventWriter.add(
                    offer.tripId(),
                    "OFFER_EXPIRED",
                    Map.of("offerId", offer.offerId(), "ambulanceId", offer.ambulanceId()));
            advanceOrEscalate(offer.tripId());
        }
        return expired.size();
    }

    @Scheduled(
            fixedDelayString = "${ambutrack.dispatch.expiry-poll-ms:1000}",
            initialDelayString = "${ambutrack.dispatch.expiry-initial-delay-ms:1000}")
    @Transactional
    public void processExpiredOffers() {
        expirePendingOffers();
    }

    @Scheduled(
            fixedDelayString = "${ambutrack.dispatch.retry-poll-ms:1000}",
            initialDelayString = "${ambutrack.dispatch.retry-initial-delay-ms:1000}")
    @Transactional
    public void retryUnassignedTrips() {
        List<UUID> tripIds = jdbcTemplate.query(
                """
                SELECT t.id
                FROM trip t
                WHERE t.status = 'DISPATCHING'
                  AND NOT EXISTS (
                      SELECT 1 FROM offer o
                      WHERE o.trip_id = t.id AND o.status = 'PENDING'
                  )
                  AND (SELECT count(*) FROM offer o WHERE o.trip_id = t.id) < 5
                ORDER BY t.created_at
                LIMIT 100
                """,
                (result, row) -> result.getObject(1, UUID.class));
        for (UUID tripId : tripIds) {
            dispatchNext(tripId);
        }
    }

    @Transactional
    public void cancelTrip(UUID tripId, String reason, String actor) {
        TripContext trip = findTrip(tripId);
        stateMachine.transition(trip.status(), TripStatus.CANCELLED);
        Instant now = clock.instant();

        List<UUID> offeredAmbulances = jdbcTemplate.query(
                "SELECT ambulance_id FROM offer WHERE trip_id = ? AND status = 'PENDING'",
                (result, row) -> result.getObject(1, UUID.class),
                tripId);
        jdbcTemplate.update(
                "UPDATE offer SET status = 'DECLINED' WHERE trip_id = ? AND status = 'PENDING'",
                tripId);
        for (UUID ambulanceId : offeredAmbulances) {
            releaseAmbulance(ambulanceId, "OFFERED");
        }
        if (trip.ambulanceId() != null) {
            releaseAmbulance(trip.ambulanceId(), "ASSIGNED");
        }
        if (jdbcTemplate.update(
                        """
                        UPDATE trip
                        SET status = 'CANCELLED', ambulance_id = NULL, updated_at = ?
                        WHERE id = ? AND status = ?
                        """,
                        java.sql.Timestamp.from(now),
                        tripId,
                        trip.status().name())
                != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Trip status has changed");
        }
        eventWriter.add(
                tripId,
                "STATUS_CHANGED",
                Map.of("from", trip.status(), "to", TripStatus.CANCELLED, "reason", reason));
        jdbcTemplate.update(
                """
                INSERT INTO audit_log (actor, action, resource, detail)
                VALUES (?, 'TRIP_CANCELLED', ?, ?::jsonb)
                """,
                actor,
                tripId.toString(),
                writeJson(Map.of("reason", reason)));
        recordOffersPerTrip(tripId);
    }

    public OfferDetails findMyPendingOffer(UUID ambulanceId) {
        List<OfferDetails> offers = jdbcTemplate.query(
                """
                SELECT o.id, o.trip_id, o.ambulance_id,
                       ST_Y(t.pickup::geometry) AS pickup_lat,
                       ST_X(t.pickup::geometry) AS pickup_lon,
                       o.expires_at
                FROM offer o
                JOIN trip t ON t.id = o.trip_id
                WHERE o.ambulance_id = ? AND o.status = 'PENDING'
                  AND o.expires_at > ?
                ORDER BY o.offered_at
                LIMIT 1
                """,
                (result, row) -> new OfferDetails(
                        result.getObject("id", UUID.class),
                        result.getObject("trip_id", UUID.class),
                        result.getObject("ambulance_id", UUID.class),
                        result.getDouble("pickup_lat"),
                        result.getDouble("pickup_lon"),
                        result.getTimestamp("expires_at").toInstant()),
                ambulanceId,
                java.sql.Timestamp.from(clock.instant()));
        return offers.isEmpty() ? null : offers.get(0);
    }

    private void advanceOrEscalate(UUID tripId) {
        int nonAcceptedOffers = jdbcTemplate.queryForObject(
                """
                SELECT count(*) FROM offer
                WHERE trip_id = ? AND status IN ('DECLINED', 'EXPIRED')
                """,
                Integer.class,
                tripId);
        if (nonAcceptedOffers >= 5) {
            TripContext trip = findTrip(tripId);
            if (trip.status() == TripStatus.DISPATCHING) {
                stateMachine.transition(TripStatus.DISPATCHING, TripStatus.ESCALATED);
                jdbcTemplate.update(
                        """
                        UPDATE trip SET status = 'ESCALATED', updated_at = ?
                        WHERE id = ? AND status = 'DISPATCHING'
                        """,
                        java.sql.Timestamp.from(clock.instant()),
                        tripId);
                eventWriter.add(
                        tripId,
                        "STATUS_CHANGED",
                        Map.of(
                                "from", TripStatus.DISPATCHING,
                                "to", TripStatus.ESCALATED,
                                "nonAcceptedOffers", nonAcceptedOffers));
                meterRegistry.counter("dispatch_escalations_total").increment();
                recordOffersPerTrip(tripId);
            }
            return;
        }
        dispatchNext(tripId);
    }

    private void releaseAmbulance(UUID ambulanceId, String expectedStatus) {
        jdbcTemplate.update(
                """
                UPDATE ambulance SET status = 'AVAILABLE', version = version + 1
                WHERE id = ? AND status = ?
                """,
                ambulanceId,
                expectedStatus);
    }

    private List<DispatchCandidate> findCandidates(TripContext trip, double radiusKm) {
        GeoResults<GeoLocation<String>> results = redisTemplate.opsForGeo().search(
                GEO_KEY,
                GeoReference.fromCoordinate(trip.pickupLon(), trip.pickupLat()),
                new Distance(radiusKm, Metrics.KILOMETERS));
        if (results == null) {
            return List.of();
        }

        Instant now = clock.instant();
        List<DispatchCandidate> candidates = new ArrayList<>();
        for (var result : results) {
            UUID ambulanceId;
            try {
                ambulanceId = UUID.fromString(result.getContent().getName());
            } catch (IllegalArgumentException exception) {
                continue;
            }

            List<AmbulanceRecord> ambulances = jdbcTemplate.query(
                    "SELECT capability, status FROM ambulance WHERE id = ?",
                    (row, index) -> new AmbulanceRecord(
                            Capability.valueOf(row.getString("capability")),
                            row.getString("status")),
                    ambulanceId);
            if (ambulances.isEmpty()
                    || !ambulances.get(0).status().equals("AVAILABLE")
                    || !supports(ambulances.get(0).capability(), trip.requiredCapability())) {
                continue;
            }

            Map<Object, Object> latest =
                    redisTemplate.opsForHash().entries("amb:latest:" + ambulanceId);
            if (latest.isEmpty()) {
                continue;
            }
            Instant locationTime = Instant.parse((String) latest.get("ts"));
            if (Duration.between(locationTime, now).abs().compareTo(MAX_LOCATION_AGE) > 0) {
                continue;
            }
            candidates.add(new DispatchCandidate(
                    ambulanceId,
                    ambulances.get(0).capability(),
                    Double.parseDouble((String) latest.get("lat")),
                    Double.parseDouble((String) latest.get("lon"))));
        }
        return candidates;
    }

    private boolean supports(Capability available, Capability required) {
        return available == Capability.ALS || available == required;
    }

    private boolean hasPendingOffer(UUID tripId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM offer WHERE trip_id = ? AND status = 'PENDING'",
                Integer.class,
                tripId);
        return count != null && count > 0;
    }

    private void lockTrip(UUID tripId) {
        List<UUID> trips = jdbcTemplate.query(
                "SELECT id FROM trip WHERE id = ? FOR UPDATE",
                (result, row) -> result.getObject(1, UUID.class),
                tripId);
        if (trips.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Trip not found");
        }
    }

    private boolean hasPreviouslyOffered(UUID tripId, UUID ambulanceId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM offer WHERE trip_id = ? AND ambulance_id = ?",
                Integer.class,
                tripId,
                ambulanceId);
        return count != null && count > 0;
    }

    private TripContext findTrip(UUID tripId) {
        List<TripContext> trips = jdbcTemplate.query(
                """
                SELECT id, status, severity, required_capability,
                       ST_Y(pickup::geometry) AS pickup_lat,
                       ST_X(pickup::geometry) AS pickup_lon,
                       ambulance_id
                FROM trip WHERE id = ?
                """,
                (result, row) -> new TripContext(
                        result.getObject("id", UUID.class),
                        TripStatus.valueOf(result.getString("status")),
                        Severity.valueOf(result.getString("severity")),
                        Capability.valueOf(result.getString("required_capability")),
                        result.getDouble("pickup_lat"),
                        result.getDouble("pickup_lon"),
                        result.getObject("ambulance_id", UUID.class)),
                tripId);
        if (trips.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Trip not found");
        }
        return trips.get(0);
    }

    private OfferRecord findOffer(UUID offerId) {
        List<OfferRecord> offers = jdbcTemplate.query(
                """
                SELECT id, trip_id, ambulance_id, status, expires_at
                FROM offer WHERE id = ?
                """,
                (result, row) -> new OfferRecord(
                        result.getObject("id", UUID.class),
                        result.getObject("trip_id", UUID.class),
                        result.getObject("ambulance_id", UUID.class),
                        result.getString("status"),
                        result.getTimestamp("expires_at").toInstant()),
                offerId);
        if (offers.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Offer not found");
        }
        return offers.get(0);
    }

    private void requireOwner(OfferRecord offer, UUID driverAmbulanceId) {
        if (!offer.ambulanceId().equals(driverAmbulanceId)) {
            throw new AccessDeniedException("Driver cannot act on another ambulance's offer");
        }
    }

    private String writeJson(Map<String, ?> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize audit details", exception);
        }
    }

    private void recordOffersPerTrip(UUID tripId) {
        Integer offerCount = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM offer WHERE trip_id = ?", Integer.class, tripId);
        if (offerCount != null) {
            DistributionSummary.builder("dispatch_offers_per_trip")
                    .register(meterRegistry)
                    .record(offerCount);
        }
    }

    private record TripContext(
            UUID tripId,
            TripStatus status,
            Severity severity,
            Capability requiredCapability,
            double pickupLat,
            double pickupLon,
            UUID ambulanceId) {
    }

    private record AmbulanceRecord(Capability capability, String status) {
    }

    private record OfferRecord(
            UUID offerId, UUID tripId, UUID ambulanceId, String status, Instant expiresAt) {
    }

    public record OfferDetails(
            UUID offerId,
            UUID tripId,
            UUID ambulanceId,
            double pickupLat,
            double pickupLon,
            Instant expiresAt) {
    }
}
