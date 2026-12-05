package com.ambutrack.api.infra.local;

import com.ambutrack.api.api.local.LocalAuthController.AuthResponse;
import com.ambutrack.api.api.local.LocalAuthController.LoginRequest;
import com.ambutrack.api.api.local.LocalAuthController.RegisterRequest;
import com.ambutrack.api.infra.security.JwtTokenService;
import com.ambutrack.api.domain.security.Role;
import com.ambutrack.api.domain.triage.Capability;
import java.time.Clock;
import java.sql.Timestamp;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Profile("local")
public class LocalAuthService {
    private final JdbcTemplate jdbcTemplate;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenService tokenService;
    private final Clock clock;
    private final StringRedisTemplate redisTemplate;

    public LocalAuthService(
            JdbcTemplate jdbcTemplate,
            PasswordEncoder passwordEncoder,
            JwtTokenService tokenService,
            Clock clock,
            StringRedisTemplate redisTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.clock = clock;
        this.redisTemplate = redisTemplate;
    }

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String username = normalizeUsername(request.username());
        if (usernameExists(username)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Username is already registered");
        }

        UUID ambulanceId = null;
        String callSign = null;
        Capability capability = null;
        if (request.role() == Role.DRIVER) {
            if (request.callSign() == null || request.callSign().isBlank()
                    || request.capability() == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Drivers must provide a call sign and capability");
            }
            callSign = request.callSign().trim();
            capability = request.capability();
            if (ambulanceExists(callSign)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Call sign is already in use");
            }
            ambulanceId = UUID.randomUUID();
            try {
                jdbcTemplate.update(
                        """
                        INSERT INTO ambulance (id, call_sign, capability, status, registered_at)
                        VALUES (?, ?, ?, 'AVAILABLE', ?)
                        """,
                        ambulanceId,
                        callSign,
                        capability.name(),
                        Timestamp.from(clock.instant()));
            } catch (DuplicateKeyException exception) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Call sign is already in use", exception);
            }
            String timestamp = clock.instant().toString();
            redisTemplate.opsForHash().putAll(
                    "amb:latest:" + ambulanceId,
                    Map.of(
                            "lat", Double.toString(LocalDemoSeedService.CENTER_LAT),
                            "lon", Double.toString(LocalDemoSeedService.CENTER_LON),
                            "speed", "0",
                            "heading", "0",
                            "ts", timestamp));
            redisTemplate.opsForGeo().add(
                    "amb:geo",
                    new Point(LocalDemoSeedService.CENTER_LON, LocalDemoSeedService.CENTER_LAT),
                    ambulanceId.toString());
        } else if (request.callSign() != null || request.capability() != null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Only drivers may register an ambulance");
        }

        UUID userId = UUID.randomUUID();
        try {
            jdbcTemplate.update(
                    """
                    INSERT INTO app_user (id, username, password_hash, role, ambulance_id)
                    VALUES (?, ?, ?, ?, ?)
                    """,
                    userId,
                    username,
                    passwordEncoder.encode(request.password()),
                    request.role().name(),
                    ambulanceId);
        } catch (DuplicateKeyException exception) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Username or ambulance is already registered", exception);
        }
        return issue(username, request.role(), ambulanceId, callSign, capability);
    }

    public AuthResponse login(LoginRequest request) {
        String username = normalizeUsername(request.username());
        List<UserRecord> users = jdbcTemplate.query(
                """
                SELECT u.username, u.password_hash, u.role, u.ambulance_id,
                       a.call_sign, a.capability
                FROM app_user u
                LEFT JOIN ambulance a ON a.id = u.ambulance_id
                WHERE lower(u.username) = ?
                """,
                (result, row) -> new UserRecord(
                        result.getString("username"),
                        result.getString("password_hash"),
                        Role.valueOf(result.getString("role")),
                        result.getObject("ambulance_id", UUID.class),
                        result.getString("call_sign"),
                        result.getString("capability")),
                username);
        if (users.isEmpty()) {
            throw invalidCredentials();
        }
        UserRecord user = users.get(0);
        if (!passwordEncoder.matches(request.password(), user.passwordHash())
                || (request.role() != null && request.role() != user.role())) {
            throw invalidCredentials();
        }
        Capability capability = user.capability() == null
                ? null
                : Capability.valueOf(user.capability());
        return issue(user.username(), user.role(), user.ambulanceId(), user.callSign(), capability);
    }

    private AuthResponse issue(
            String username,
            Role role,
            UUID ambulanceId,
            String callSign,
            Capability capability) {
        JwtTokenService.IssuedToken token = tokenService.issue(role, ambulanceId, username);
        return new AuthResponse(
                token.accessToken(), token.expiresAt(), username, role, ambulanceId, callSign, capability);
    }

    private boolean usernameExists(String username) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM app_user WHERE lower(username) = ?)",
                Boolean.class,
                username));
    }

    private boolean ambulanceExists(String callSign) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM ambulance WHERE lower(call_sign) = lower(?))",
                Boolean.class,
                callSign));
    }

    private String normalizeUsername(String username) {
        return username.trim().toLowerCase(Locale.ROOT);
    }

    private ResponseStatusException invalidCredentials() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid username or password");
    }

    private record UserRecord(
            String username,
            String passwordHash,
            Role role,
            UUID ambulanceId,
            String callSign,
            String capability) {
    }
}
