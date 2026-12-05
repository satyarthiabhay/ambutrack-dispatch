package com.ambutrack.api.api.local;

import com.ambutrack.api.api.security.AmbulanceAccess;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.transaction.annotation.Transactional;

import com.ambutrack.api.infra.local.LocalDemoSeedService;
import com.ambutrack.api.infra.local.LocalDemoSimulationService;
@RestController
@Profile("local")
public class LocalDemoController {
    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;
    private final LocalDemoSimulationService simulationService;
    private final LocalDemoSeedService seedService;
    private final Clock clock;

    public LocalDemoController(
            JdbcTemplate jdbcTemplate,
            StringRedisTemplate redisTemplate,
            LocalDemoSimulationService simulationService,
            LocalDemoSeedService seedService,
            Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
        this.simulationService = simulationService;
        this.seedService = seedService;
        this.clock = clock;
    }

    @PostMapping("/v1/demo/reset")
    @PreAuthorize("hasRole('DISPATCHER')")
    @Transactional
    public ResponseEntity<Void> reset() {
        jdbcTemplate.update("DELETE FROM ambulance_location");
        jdbcTemplate.update("DELETE FROM trip_event");
        jdbcTemplate.update("DELETE FROM offer");
        jdbcTemplate.update("DELETE FROM trip_triage");
        jdbcTemplate.update("DELETE FROM trip");
        jdbcTemplate.update("DELETE FROM audit_log");
        jdbcTemplate.update(
                "UPDATE ambulance SET status = 'AVAILABLE', last_ping_at = NULL, "
                        + "registered_at = ?, version = version + 1",
                Timestamp.from(clock.instant()));
        List<UUID> ambulanceIds = jdbcTemplate.query(
                "SELECT id FROM ambulance",
                (result, row) -> result.getObject(1, UUID.class));
        redisTemplate.delete("amb:geo");
        for (UUID ambulanceId : ambulanceIds) {
            redisTemplate.delete("amb:latest:" + ambulanceId);
        }
        simulationService.reset();
        seedService.seed();
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/v1/demo/offline")
    @PreAuthorize("hasRole('DRIVER')")
    public ResponseEntity<Void> goOffline(@AuthenticationPrincipal Jwt jwt) {
        simulationService.goOffline(AmbulanceAccess.ambulanceId(jwt));
        return ResponseEntity.noContent().build();
    }
}
