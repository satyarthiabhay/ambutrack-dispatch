package com.ambutrack.api.infra.ambulance;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AmbulanceStaleDetectionService {
    private static final Duration STALE_AFTER = Duration.ofSeconds(30);

    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;
    private final Clock clock;

    public AmbulanceStaleDetectionService(
            JdbcTemplate jdbcTemplate,
            StringRedisTemplate redisTemplate,
            Clock clock,
            @Value("${ambutrack.stale-detection.poll-ms:5000}") long pollIntervalMillis) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
        this.clock = clock;
        if (pollIntervalMillis < 1) {
            throw new IllegalArgumentException("Stale detection poll interval must be positive");
        }
    }

    @Transactional
    public int markStaleAmbulances() {
        Timestamp cutoff = Timestamp.from(clock.instant().minus(STALE_AFTER));
        List<UUID> stale = jdbcTemplate.query(
                """
                UPDATE ambulance
                SET status = 'STALE', version = version + 1
                WHERE id IN (
                    SELECT id
                    FROM ambulance
                    WHERE status = 'AVAILABLE'
                      AND COALESCE(last_ping_at, registered_at) < ?
                    FOR UPDATE SKIP LOCKED
                )
                RETURNING id
                """,
                (result, row) -> result.getObject(1, UUID.class),
                cutoff);
        for (UUID ambulanceId : stale) {
            redisTemplate.opsForGeo().remove("amb:geo", ambulanceId.toString());
        }
        return stale.size();
    }

    @Scheduled(
            fixedDelayString = "${ambutrack.stale-detection.poll-ms:5000}",
            initialDelayString = "${ambutrack.stale-detection.initial-delay-ms:5000}")
    @Transactional
    public void detectStaleAmbulances() {
        markStaleAmbulances();
    }
}
