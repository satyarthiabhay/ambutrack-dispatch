package com.ambutrack.api.infra.ambulance;

import com.ambutrack.api.domain.AmbulanceStatus;
import com.ambutrack.api.domain.triage.Capability;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.ambutrack.api.api.ambulance.AmbulanceRegistrationResponse;
@Service
public class AmbulanceRegistrationService {
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    public AmbulanceRegistrationService(JdbcTemplate jdbcTemplate, Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    @Transactional
    public AmbulanceRegistrationResponse register(String callSign, Capability capability) {
        List<AmbulanceRegistrationResponse> registered = jdbcTemplate.query(
                """
                INSERT INTO ambulance (call_sign, capability, status, registered_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (call_sign) DO UPDATE
                    SET capability = EXCLUDED.capability
                RETURNING id, call_sign, status
                """,
                (result, row) -> new AmbulanceRegistrationResponse(
                        result.getObject("id", UUID.class),
                        result.getString("call_sign"),
                        AmbulanceStatus.valueOf(result.getString("status"))),
                callSign,
                capability.name(),
                AmbulanceStatus.AVAILABLE.name(),
                java.sql.Timestamp.from(clock.instant()));
        return registered.get(0);
    }
}
