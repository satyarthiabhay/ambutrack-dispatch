package com.ambutrack.processor.infra;

import com.ambutrack.common.LocationPing;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LocationHistoryWriter {
    private static final String INSERT_LOCATION = """
            INSERT INTO ambulance_location (
                ambulance_id, ts, location, speed_kmh, heading, anomalous
            ) VALUES (?, ?, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, ?, ?, ?)
            ON CONFLICT (ambulance_id, ts) DO NOTHING
            """;

    private final JdbcTemplate jdbcTemplate;

    public LocationHistoryWriter(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public void persistBatch(List<LocationPing> pings) {
        if (pings.isEmpty()) {
            return;
        }

        Map<UUID, PreviousLocation> previousByAmbulance = new HashMap<>();
        Set<UUID> loadedAmbulances = new HashSet<>();
        List<StoredLocation> locations = new ArrayList<>(pings.size());
        for (LocationPing ping : pings) {
            if (loadedAmbulances.add(ping.ambulanceId())) {
                PreviousLocation previous = findLatestValidLocation(ping.ambulanceId());
                if (previous != null) {
                    previousByAmbulance.put(ping.ambulanceId(), previous);
                }
            }

            PreviousLocation previous = previousByAmbulance.get(ping.ambulanceId());
            boolean anomalous = previous != null
                    && ping.timestamp().isAfter(previous.timestamp())
                    && impliedSpeedKmh(previous, ping) > 250.0;
            locations.add(new StoredLocation(ping, anomalous));
            if (!anomalous && (previous == null || ping.timestamp().isAfter(previous.timestamp()))) {
                previousByAmbulance.put(
                        ping.ambulanceId(),
                        new PreviousLocation(ping.lat(), ping.lon(), ping.timestamp()));
            }
        }

        jdbcTemplate.batchUpdate(INSERT_LOCATION, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement statement, int index) throws SQLException {
                StoredLocation location = locations.get(index);
                LocationPing ping = location.ping();
                statement.setObject(1, ping.ambulanceId());
                statement.setTimestamp(2, Timestamp.from(ping.timestamp()));
                statement.setDouble(3, ping.lon());
                statement.setDouble(4, ping.lat());
                statement.setDouble(5, ping.speedKmh());
                statement.setDouble(6, ping.heading());
                statement.setBoolean(7, location.anomalous());
            }

            @Override
            public int getBatchSize() {
                return locations.size();
            }
        });

        Map<UUID, Instant> latestValidPing = new HashMap<>();
        for (StoredLocation location : locations) {
            if (!location.anomalous()) {
                latestValidPing.merge(
                        location.ping().ambulanceId(),
                        location.ping().timestamp(),
                        (first, second) -> first.isAfter(second) ? first : second);
            }
        }
        latestValidPing.forEach((ambulanceId, timestamp) -> jdbcTemplate.update(
                """
            UPDATE ambulance a
                SET last_ping_at = ?,
                status = CASE
                    WHEN a.status = 'STALE' AND EXISTS (
                        SELECT 1 FROM offer o
                        WHERE o.ambulance_id = a.id
                          AND o.status = 'PENDING'
                          AND o.expires_at > CURRENT_TIMESTAMP
                    ) THEN 'OFFERED'
                    WHEN a.status = 'STALE' AND EXISTS (
                        SELECT 1 FROM trip t
                        WHERE t.ambulance_id = a.id
                          AND t.status IN (
                              'ASSIGNED', 'EN_ROUTE_TO_PATIENT', 'ON_SCENE',
                              'TRANSPORTING', 'AT_HOSPITAL'
                          )
                    ) THEN 'ASSIGNED'
                    WHEN a.status = 'STALE' THEN 'AVAILABLE'
                    ELSE a.status
                END,
                version = CASE WHEN a.status = 'STALE' THEN a.version + 1 ELSE a.version END
            WHERE a.id = ? AND (a.last_ping_at IS NULL OR a.last_ping_at < ?)
                """,
                Timestamp.from(timestamp),
                ambulanceId,
                Timestamp.from(timestamp)));
    }

    private PreviousLocation findLatestValidLocation(UUID ambulanceId) {
        List<PreviousLocation> locations = jdbcTemplate.query(
                """
                SELECT ST_Y(location::geometry) AS lat,
                       ST_X(location::geometry) AS lon,
                       ts
                FROM ambulance_location
                WHERE ambulance_id = ? AND anomalous = false
                ORDER BY ts DESC
                LIMIT 1
                """,
                (result, row) -> new PreviousLocation(
                        result.getDouble("lat"),
                        result.getDouble("lon"),
                        result.getTimestamp("ts").toInstant()),
                ambulanceId);
        return locations.isEmpty() ? null : locations.get(0);
    }

    private double impliedSpeedKmh(PreviousLocation previous, LocationPing current) {
        double distanceKm = RedisLocationUpdater.haversineKm(
                previous.lat(), previous.lon(), current.lat(), current.lon());
        Duration elapsed = Duration.between(previous.timestamp(), current.timestamp());
        double elapsedHours =
                (elapsed.getSeconds() + elapsed.getNano() / 1_000_000_000.0) / 3600.0;
        return distanceKm / elapsedHours;
    }

    private record PreviousLocation(double lat, double lon, Instant timestamp) {
    }

    private record StoredLocation(LocationPing ping, boolean anomalous) {
    }
}
