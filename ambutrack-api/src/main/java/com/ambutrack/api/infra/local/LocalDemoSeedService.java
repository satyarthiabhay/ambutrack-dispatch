package com.ambutrack.api.infra.local;

import com.ambutrack.api.domain.triage.Capability;
import com.ambutrack.common.SeededFleetMovement;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
@Profile("local")
public class LocalDemoSeedService implements ApplicationRunner {
    static final int FLEET_SIZE = 25;
    static final String MANUAL_DRIVER_CALL_SIGN = "AMB-0001";
    static final double CENTER_LAT = 12.9716;
    static final double CENTER_LON = 77.5946;

    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public LocalDemoSeedService(
            JdbcTemplate jdbcTemplate,
            StringRedisTemplate redisTemplate,
            PasswordEncoder passwordEncoder,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        seed();
    }

    public void seed() {
        SeededFleetMovement movement = newMovement();
        Timestamp now = Timestamp.from(clock.instant());
        for (SeededFleetMovement.Position position : movement.positions()) {
            UUID id = stableId(position.callSign());
            jdbcTemplate.update(
                    """
                    INSERT INTO ambulance (id, call_sign, capability, status, registered_at)
                    VALUES (?, ?, ?, 'AVAILABLE', ?)
                    ON CONFLICT (call_sign) DO UPDATE
                    SET capability = EXCLUDED.capability
                    """,
                    id,
                    position.callSign(),
                    (Integer.parseInt(position.callSign().substring(4)) % 2 == 0
                            ? Capability.BLS
                            : Capability.ALS).name(),
                    now);
            UUID ambulanceId = jdbcTemplate.queryForObject(
                    "SELECT id FROM ambulance WHERE call_sign = ?",
                    UUID.class,
                    position.callSign());
            storePosition(ambulanceId, position, clock.instant().toString());
        }

        seedUser("demo-caller", "CALLER", null);
        seedUser("demo-dispatcher", "DISPATCHER", null);
        UUID demoDriverAmbulance = jdbcTemplate.queryForObject(
                "SELECT id FROM ambulance WHERE call_sign = ?",
                UUID.class,
                MANUAL_DRIVER_CALL_SIGN);
        seedUser("demo-driver", "DRIVER", demoDriverAmbulance);
    }

    static SeededFleetMovement newMovement() {
        SeededFleetMovement movement = new SeededFleetMovement(FLEET_SIZE, 20, 42, 0, 0);
        movement.setPosition(MANUAL_DRIVER_CALL_SIGN, CENTER_LAT, CENTER_LON);
        for (int index = 2; index <= FLEET_SIZE; index++) {
            double angle = 2 * Math.PI * (index - 2) / (FLEET_SIZE - 1);
            double latitude = CENTER_LAT + Math.sin(angle) * 0.03;
            double longitude = CENTER_LON
                    + Math.cos(angle) * 0.03 / Math.cos(Math.toRadians(CENTER_LAT));
            movement.setPosition(String.format("AMB-%04d", index), latitude, longitude);
        }
        return movement;
    }

    void storePosition(
            UUID ambulanceId, SeededFleetMovement.Position position, String timestamp) {
        String key = "amb:latest:" + ambulanceId;
        redisTemplate.opsForHash().putAll(
                key,
                Map.of(
                        "lat", Double.toString(position.lat()),
                        "lon", Double.toString(position.lon()),
                        "speed", Double.toString(position.speedKmh()),
                        "heading", Double.toString(position.heading()),
                        "ts", timestamp));
        redisTemplate.opsForGeo().add(
                "amb:geo",
                new Point(position.lon(), position.lat()),
                ambulanceId.toString());
    }

    private void seedUser(String username, String role, UUID ambulanceId) {
        jdbcTemplate.update(
                """
                INSERT INTO app_user (id, username, password_hash, role, ambulance_id)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT DO NOTHING
                """,
                stableId("user:" + username),
                username,
                passwordEncoder.encode("demo123"),
                role,
                ambulanceId);
    }

    private UUID stableId(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
    }
}
