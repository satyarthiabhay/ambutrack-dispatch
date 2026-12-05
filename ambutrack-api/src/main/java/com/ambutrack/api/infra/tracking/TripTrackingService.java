package com.ambutrack.api.infra.tracking;

import com.ambutrack.api.infra.dispatch.TripEventWriter;
import com.ambutrack.api.domain.IllegalTripTransitionException;
import com.ambutrack.api.domain.TripStateMachine;
import com.ambutrack.api.domain.TripStatus;
import com.ambutrack.api.domain.triage.Severity;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class TripTrackingService {
    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;
    private final Clock clock;
    private final TripEventWriter eventWriter;
    private final ObjectMapper objectMapper;
    private final TripStateMachine stateMachine;

    public TripTrackingService(
            JdbcTemplate jdbcTemplate,
            StringRedisTemplate redisTemplate,
            Clock clock,
            TripEventWriter eventWriter,
            ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
        this.clock = clock;
        this.eventWriter = eventWriter;
        this.objectMapper = objectMapper;
        this.stateMachine = new TripStateMachine(clock);
    }

    public List<FleetPosition> fleet(BoundingBox box) {
        double centerLat = (box.minLat() + box.maxLat()) / 2.0;
        double centerLon = (box.minLon() + box.maxLon()) / 2.0;
        double radiusKm = Math.max(
                haversineKm(centerLat, centerLon, box.minLat(), box.minLon()),
                haversineKm(centerLat, centerLon, box.maxLat(), box.maxLon()));
        var matches = redisTemplate.opsForGeo().radius(
                "amb:geo",
                new Circle(
                        new Point(centerLon, centerLat),
                        new Distance(radiusKm + 0.01, Metrics.KILOMETERS)));
        if (matches == null) {
            return List.of();
        }

        List<FleetPosition> fleet = new ArrayList<>();
        for (var match : matches) {
            UUID ambulanceId;
            try {
                ambulanceId = UUID.fromString(match.getContent().getName());
            } catch (IllegalArgumentException exception) {
                continue;
            }
            Map<Object, Object> position =
                    redisTemplate.opsForHash().entries("amb:latest:" + ambulanceId);
            if (position.isEmpty()) {
                continue;
            }
            double lat = Double.parseDouble((String) position.get("lat"));
            double lon = Double.parseDouble((String) position.get("lon"));
            if (lat < box.minLat() || lat > box.maxLat()
                    || lon < box.minLon() || lon > box.maxLon()) {
                continue;
            }
            List<String> statuses = jdbcTemplate.query(
                    "SELECT status FROM ambulance WHERE id = ?",
                    (result, row) -> result.getString(1),
                    ambulanceId);
            if (!statuses.isEmpty()) {
                fleet.add(new FleetPosition(
                        ambulanceId,
                        statuses.get(0),
                        lat,
                        lon,
                        Instant.parse((String) position.get("ts"))));
            }
        }
        return List.copyOf(fleet);
    }

    public List<TripSummary> trips(TripStatus status) {
        String statusFilter = status == null
                ? "t.status NOT IN ('COMPLETED', 'CANCELLED')"
                : "t.status = ?";
        String query = """
                SELECT t.id, t.status, t.severity, t.triage_source, t.ambulance_id,
                       a.call_sign AS ambulance_call_sign, t.created_at
                FROM trip t
                LEFT JOIN ambulance a ON a.id = t.ambulance_id
                WHERE %s
                ORDER BY t.created_at DESC, t.id DESC
                LIMIT 50
                """.formatted(statusFilter);
        var summaries = status == null
                ? jdbcTemplate.query(query, (result, row) -> new TripSummary(
                        result.getObject("id", UUID.class),
                        TripStatus.valueOf(result.getString("status")),
                        Severity.valueOf(result.getString("severity")),
                        result.getString("triage_source"),
                        result.getObject("ambulance_id", UUID.class),
                        result.getString("ambulance_call_sign"),
                        result.getTimestamp("created_at").toInstant()))
                : jdbcTemplate.query(query, (result, row) -> new TripSummary(
                        result.getObject("id", UUID.class),
                        TripStatus.valueOf(result.getString("status")),
                        Severity.valueOf(result.getString("severity")),
                        result.getString("triage_source"),
                        result.getObject("ambulance_id", UUID.class),
                        result.getString("ambulance_call_sign"),
                        result.getTimestamp("created_at").toInstant()),
                        status.name());
        return List.copyOf(summaries);
    }

    public List<TimelineEntry> timeline(UUID tripId) {
        requireTrip(tripId);
        return jdbcTemplate.query(
                """
                SELECT id, type, detail::text AS detail, created_at
                FROM trip_event WHERE trip_id = ? ORDER BY id
                """,
                (result, row) -> new TimelineEntry(
                        result.getLong("id"),
                        result.getString("type"),
                        parseJson(result.getString("detail")),
                        result.getTimestamp("created_at").toInstant()),
                tripId);
    }

    public List<TrackPoint> track(UUID tripId) {
        requireTrip(tripId);
        return jdbcTemplate.query(
                """
                SELECT ts, speed_kmh, heading, anomalous, ST_Y(location::geometry) AS lat,
                       ST_X(location::geometry) AS lon
                FROM ambulance_location
                WHERE ambulance_id = (
                    SELECT ambulance_id FROM trip WHERE id = ?
                )
                ORDER BY ts
                """,
                (result, row) -> new TrackPoint(
                        result.getTimestamp("ts").toInstant(),
                        result.getDouble("lat"),
                        result.getDouble("lon"),
                        result.getDouble("speed_kmh"),
                        result.getDouble("heading"),
                        result.getBoolean("anomalous")),
                tripId);
    }

    @Transactional(noRollbackFor = IllegalTripTransitionException.class)
    public void changeStatus(UUID tripId, UUID driverAmbulanceId, TripStatus target) {
        List<TripState> states = jdbcTemplate.query(
                "SELECT status, ambulance_id FROM trip WHERE id = ? FOR UPDATE",
                (result, row) -> new TripState(
                        TripStatus.valueOf(result.getString("status")),
                        result.getObject("ambulance_id", UUID.class)),
                tripId);
        if (states.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Trip not found");
        }
        TripState trip = states.get(0);
        if (!driverAmbulanceId.equals(trip.ambulanceId())) {
            throw new AccessDeniedException("Driver is not assigned to this trip");
        }
        try {
            stateMachine.transition(trip.status(), target);
        } catch (IllegalTripTransitionException exception) {
            jdbcTemplate.update(
                    """
                    INSERT INTO audit_log (actor, action, resource, detail)
                    VALUES (?, 'ILLEGAL_TRIP_TRANSITION', ?, ?::jsonb)
                    """,
                    driverAmbulanceId.toString(),
                    tripId.toString(),
                    writeJson(Map.of("from", trip.status(), "to", target)));
            throw exception;
        }
        Instant now = clock.instant();
        if (jdbcTemplate.update(
                        """
                        UPDATE trip SET status = ?, updated_at = ?
                        WHERE id = ? AND status = ?
                        """,
                        target.name(),
                        Timestamp.from(now),
                        tripId,
                        trip.status().name())
                != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Trip status has changed");
        }
        eventWriter.add(
                tripId,
                "STATUS_CHANGED",
                Map.of("from", trip.status(), "to", target, "ambulanceId", driverAmbulanceId));
        if (target == TripStatus.COMPLETED) {
            jdbcTemplate.update(
                    """
                    UPDATE ambulance SET status = 'AVAILABLE', version = version + 1
                    WHERE id = ? AND status = 'ASSIGNED'
                    """,
                    driverAmbulanceId);
        }
    }

    private void requireTrip(UUID tripId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM trip WHERE id = ?", Integer.class, tripId);
        if (count == null || count == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Trip not found");
        }
    }

    private JsonNode parseJson(String value) {
        try {
            return objectMapper.readTree(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Invalid trip event JSON in database", exception);
        }
    }

    private String writeJson(Map<String, ?> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize audit details", exception);
        }
    }

    private double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double latitudeDelta = Math.toRadians(lat2 - lat1);
        double longitudeDelta = Math.toRadians(lon2 - lon1);
        double a = Math.sin(latitudeDelta / 2) * Math.sin(latitudeDelta / 2)
                + Math.cos(Math.toRadians(lat1))
                        * Math.cos(Math.toRadians(lat2))
                        * Math.sin(longitudeDelta / 2)
                        * Math.sin(longitudeDelta / 2);
        return 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private record TripState(TripStatus status, UUID ambulanceId) {
    }

    public record BoundingBox(double minLon, double minLat, double maxLon, double maxLat) {
        public BoundingBox {
            if (!Double.isFinite(minLon) || !Double.isFinite(minLat)
                    || !Double.isFinite(maxLon) || !Double.isFinite(maxLat)
                    || minLon < -180 || maxLon > 180 || minLat < -90 || maxLat > 90
                    || minLon >= maxLon || minLat >= maxLat) {
                throw new IllegalArgumentException("Invalid fleet bounding box");
            }
        }
    }

    public record FleetPosition(
            UUID ambulanceId, String status, double lat, double lon, Instant timestamp) {
    }

    public record TripSummary(
            UUID tripId,
            TripStatus status,
            Severity severity,
            String triageSource,
            UUID assignedAmbulanceId,
            String assignedAmbulanceCallSign,
            Instant createdAt) {
    }

    public record TimelineEntry(long id, String type, JsonNode detail, Instant createdAt) {
    }

    public record TrackPoint(
            Instant timestamp,
            double lat,
            double lon,
            double speedKmh,
            double heading,
            boolean anomalous) {
    }
}
