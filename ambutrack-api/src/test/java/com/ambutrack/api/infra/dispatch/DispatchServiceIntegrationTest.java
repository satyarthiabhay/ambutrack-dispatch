package com.ambutrack.api.infra.dispatch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ambutrack.api.AbstractPostgresIntegrationTest;
import com.ambutrack.api.infra.ambulance.AmbulanceStaleDetectionService;
import com.ambutrack.api.domain.TripStatus;
import com.ambutrack.api.infra.security.JwtTokenService;
import com.ambutrack.api.domain.security.Role;
import com.ambutrack.api.domain.triage.Capability;
import com.ambutrack.api.domain.triage.Severity;
import com.ambutrack.api.infra.tracking.TripTrackingService;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoLocation;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.server.ResponseStatusException;

@Import(DispatchServiceIntegrationTest.TestClockConfiguration.class)
@DirtiesContext
class DispatchServiceIntegrationTest extends AbstractPostgresIntegrationTest {
    private static final double PICKUP_LAT = 12.9716;
    private static final double PICKUP_LON = 77.5946;

    @Autowired
    private DispatchService dispatchService;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private TestClock clock;

    @Autowired
    private Environment environment;

    @Autowired
    private AmbulanceStaleDetectionService staleDetectionService;

    @Autowired
    private TripTrackingService tripTrackingService;

    @Autowired
    private TestRestTemplate testRestTemplate;

    @Autowired
    private JwtEncoder jwtEncoder;

    @BeforeEach
    void clearDispatchFixtures() {
        assertThat(environment.getProperty("ambutrack.dispatch.expiry-poll-ms"))
                .isEqualTo("3600000");
        assertThat(environment.getProperty("ambutrack.dispatch.expiry-initial-delay-ms"))
                .isEqualTo("3600000");
        assertThat(environment.getProperty("ambutrack.dispatch.retry-poll-ms"))
                .isEqualTo("3600000");
        assertThat(environment.getProperty("ambutrack.dispatch.retry-initial-delay-ms"))
                .isEqualTo("3600000");
        assertThat(environment.getProperty("ambutrack.stale-detection.poll-ms"))
                .isEqualTo("3600000");
        assertThat(environment.getProperty("ambutrack.stale-detection.initial-delay-ms"))
                .isEqualTo("3600000");
        jdbcTemplate.update("DELETE FROM trip_event");
        jdbcTemplate.update("DELETE FROM offer");
        jdbcTemplate.update("DELETE FROM trip_triage");
        jdbcTemplate.update("DELETE FROM trip");
        jdbcTemplate.update("DELETE FROM ambulance_location");
        jdbcTemplate.update("DELETE FROM app_user");
        jdbcTemplate.update("DELETE FROM ambulance");
        redisTemplate.delete("amb:geo");
    }

    @Test
    void offersTheExpectedFixedFleetCandidateAndDeclineMovesToNext() {
        UUID tripId = createTrip(Severity.MEDIUM, Capability.BLS);
        UUID blsId = createAmbulance(Capability.BLS, PICKUP_LAT, PICKUP_LON);
        UUID alsId = createAmbulance(Capability.ALS, PICKUP_LAT + 0.001, PICKUP_LON);

        DispatchService.OfferDetails first = dispatchService.dispatchNext(tripId);
        assertThat(first).isNotNull();
        assertThat(first.ambulanceId()).isEqualTo(blsId);

        dispatchService.declineOffer(first.offerId(), blsId);
        DispatchService.OfferDetails second = dispatchService.findMyPendingOffer(alsId);
        assertThat(second).isNotNull();
        assertThat(second.tripId()).isEqualTo(tripId);
        assertThat(second.ambulanceId()).isEqualTo(alsId);
    }

    @Test
    void expiresFiveOffersThenEscalatesUsingTheInjectedClock() {
        UUID tripId = createTrip(Severity.CRITICAL, Capability.BLS);
        List<UUID> ambulanceIds = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ambulanceIds.add(createAmbulance(
                    Capability.BLS, PICKUP_LAT + i * 0.0001, PICKUP_LON));
        }

        DispatchService.OfferDetails offer = dispatchService.dispatchNext(tripId);
        for (int i = 0; i < 5; i++) {
            assertThat(offer).isNotNull();
            refreshAmbulanceLocations(ambulanceIds);
            clock.advance(Duration.ofSeconds(20));
            assertThat(dispatchService.expirePendingOffers()).isEqualTo(1);
            if (i < 4) {
                offer = null;
                for (UUID ambulanceId : ambulanceIds) {
                    offer = dispatchService.findMyPendingOffer(ambulanceId);
                    if (offer != null) {
                        break;
                    }
                }
            }
        }

        assertThat(jdbcTemplate.queryForObject(
                        "SELECT status FROM trip WHERE id = ?", String.class, tripId))
                .isEqualTo(TripStatus.ESCALATED.name());
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM offer WHERE trip_id = ? AND status = 'EXPIRED'",
                        Integer.class,
                        tripId))
                .isEqualTo(5);
    }

    @Test
    void simultaneousEmergenciesNeverClaimTheSameAmbulanceAcrossOneHundredRaces()
            throws Exception {
        UUID ambulanceId = createAmbulance(Capability.BLS, PICKUP_LAT, PICKUP_LON);
        var executor = Executors.newFixedThreadPool(2);
        try {
            for (int attempt = 0; attempt < 100; attempt++) {
                jdbcTemplate.update(
                        "UPDATE ambulance SET status = 'AVAILABLE' WHERE id = ?", ambulanceId);
                UUID firstTrip = createTrip(Severity.CRITICAL, Capability.BLS);
                UUID secondTrip = createTrip(Severity.CRITICAL, Capability.BLS);
                List<Callable<DispatchService.OfferDetails>> requests = List.of(
                        () -> dispatchService.dispatchNext(firstTrip),
                        () -> dispatchService.dispatchNext(secondTrip));
                List<Future<DispatchService.OfferDetails>> results =
                        executor.invokeAll(requests);

                int winners = 0;
                for (Future<DispatchService.OfferDetails> result : results) {
                    if (result.get() != null) {
                        winners++;
                    }
                }
                String ambulanceStatus = jdbcTemplate.queryForObject(
                        "SELECT status FROM ambulance WHERE id = ?", String.class, ambulanceId);
                assertThat(winners)
                        .as(
                                "race %s: ambulance status=%s, location=%s, clock=%s",
                                attempt,
                                ambulanceStatus,
                                redisTemplate.opsForHash()
                                        .entries("amb:latest:" + ambulanceId),
                                clock.instant())
                        .isEqualTo(1);
                assertThat(jdbcTemplate.queryForObject(
                                "SELECT count(*) FROM offer WHERE trip_id IN (?, ?)",
                                Integer.class,
                                firstTrip,
                                secondTrip))
                        .isEqualTo(1);
                assertThat(jdbcTemplate.queryForObject(
                                "SELECT status FROM ambulance WHERE id = ?",
                                String.class,
                                ambulanceId))
                        .isEqualTo("OFFERED");
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void cancellationAuditsAndReleasesAnOfferedAmbulance() {
        UUID tripId = createTrip(Severity.CRITICAL, Capability.BLS);
        UUID ambulanceId = createAmbulance(Capability.BLS, PICKUP_LAT, PICKUP_LON);
        DispatchService.OfferDetails offer = dispatchService.dispatchNext(tripId);
        assertThat(offer).isNotNull();

        dispatchService.cancelTrip(tripId, "Caller withdrew request", "dispatcher@example.test");

        assertThat(jdbcTemplate.queryForObject(
                        "SELECT status FROM ambulance WHERE id = ?", String.class, ambulanceId))
                .isEqualTo("AVAILABLE");
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM audit_log WHERE resource = ? AND action = 'TRIP_CANCELLED'",
                        Integer.class,
                        tripId.toString()))
                .isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT status FROM trip WHERE id = ?", String.class, tripId))
                .isEqualTo(TripStatus.CANCELLED.name());
    }

    @Test
    void dispatcherCanListActiveTripSummariesAndFilterByStatus() {
        UUID ambulanceId = createAmbulance(Capability.BLS, PICKUP_LAT, PICKUP_LON);
        UUID escalatedTrip = createTrip(Severity.CRITICAL, Capability.BLS);
        jdbcTemplate.update(
                "UPDATE trip SET status = 'ESCALATED', ambulance_id = ? WHERE id = ?",
                ambulanceId,
                escalatedTrip);
        UUID completedTrip = createTrip(Severity.LOW, Capability.BLS);
        jdbcTemplate.update(
                "UPDATE trip SET status = 'COMPLETED' WHERE id = ?", completedTrip);

        ResponseEntity<JsonNode> activeResponse =
                listTrips("", Role.DISPATCHER);
        assertThat(activeResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(activeResponse.getBody()).hasSize(1);
        JsonNode summary = activeResponse.getBody().get(0);
        assertThat(summary.get("tripId").asText()).isEqualTo(escalatedTrip.toString());
        assertThat(summary.get("status").asText()).isEqualTo("ESCALATED");
        assertThat(summary.get("severity").asText()).isEqualTo("CRITICAL");
        assertThat(summary.get("triageSource").asText()).isEqualTo("RULES");
        assertThat(summary.get("assignedAmbulanceId").asText())
                .isEqualTo(ambulanceId.toString());
        assertThat(summary.get("assignedAmbulanceCallSign").asText())
                .isEqualTo("TEST-" + ambulanceId);

        ResponseEntity<JsonNode> filteredResponse =
                listTrips("?status=ESCALATED", Role.DISPATCHER);
        assertThat(filteredResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(filteredResponse.getBody()).hasSize(1);
        assertThat(filteredResponse.getBody().get(0).get("tripId").asText())
                .isEqualTo(escalatedTrip.toString());
    }

    @Test
    void tripListNeverReturnsMoreThanFiftyRows() {
        for (int i = 0; i < 51; i++) {
            createTrip(Severity.MEDIUM, Capability.BLS);
        }

        ResponseEntity<JsonNode> response =
                listTrips("?status=DISPATCHING", Role.DISPATCHER);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).hasSize(50);
    }

    @Test
    void tripListRequiresDispatcherRole() {
        ResponseEntity<String> anonymousResponse =
                testRestTemplate.getForEntity("/v1/trips", String.class);
        assertThat(anonymousResponse.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(
                issueToken(Role.DRIVER, UUID.randomUUID()));
        ResponseEntity<String> driverResponse = testRestTemplate.exchange(
                "/v1/trips",
                HttpMethod.GET,
                new HttpEntity<>(headers),
                String.class);
        assertThat(driverResponse.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void demoPageIsServedWithoutAuthentication() {
        ResponseEntity<String> staticFile =
                testRestTemplate.getForEntity("/demo/index.html", String.class);
        assertThat(staticFile.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(staticFile.getBody()).contains("AmbuTrack Demo");

        ResponseEntity<String> response =
                testRestTemplate.getForEntity("/demo/", String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("AmbuTrack Demo");
    }

    @Test
    void expiredOfferCannotBeAccepted() {
        UUID tripId = createTrip(Severity.CRITICAL, Capability.BLS);
        UUID ambulanceId = createAmbulance(Capability.BLS, PICKUP_LAT, PICKUP_LON);
        DispatchService.OfferDetails offer = dispatchService.dispatchNext(tripId);
        assertThat(offer).isNotNull();
        clock.advance(Duration.ofSeconds(20));

        assertThatThrownBy(() -> dispatchService.acceptOffer(offer.offerId(), ambulanceId))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(exception -> ((ResponseStatusException) exception).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void acceptingOfferAssignsTheTripAndAmbulance() {
        UUID tripId = createTrip(Severity.CRITICAL, Capability.BLS);
        UUID ambulanceId = createAmbulance(Capability.BLS, PICKUP_LAT, PICKUP_LON);
        DispatchService.OfferDetails offer = dispatchService.dispatchNext(tripId);
        assertThat(offer).isNotNull();

        dispatchService.acceptOffer(offer.offerId(), ambulanceId);

        assertThat(jdbcTemplate.queryForObject(
                        "SELECT status FROM trip WHERE id = ?", String.class, tripId))
                .isEqualTo(TripStatus.ASSIGNED.name());
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT ambulance_id FROM trip WHERE id = ?", UUID.class, tripId))
                .isEqualTo(ambulanceId);
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT status FROM ambulance WHERE id = ?", String.class, ambulanceId))
                .isEqualTo("ASSIGNED");
    }

    @Test
    void staleAmbulanceIsRemovedFromTheCandidateSet() {
        UUID ambulanceId = createAmbulance(Capability.BLS, PICKUP_LAT, PICKUP_LON);
        clock.advance(Duration.ofSeconds(31));

        assertThat(staleDetectionService.markStaleAmbulances()).isGreaterThanOrEqualTo(1);
        UUID tripId = createTrip(Severity.CRITICAL, Capability.BLS);

        assertThat(dispatchService.dispatchNext(tripId)).isNull();
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT status FROM ambulance WHERE id = ?", String.class, ambulanceId))
                .isEqualTo("STALE");
        List<Point> positions =
                redisTemplate.opsForGeo().position("amb:geo", ambulanceId.toString());
        assertThat(positions).hasSize(1);
        assertThat(positions.get(0)).isNull();
    }

    @Test
    void staleDetectionDoesNotOverwriteOfferedOrAssignedStatus() {
        UUID offeredId = createAmbulance(Capability.BLS, PICKUP_LAT, PICKUP_LON);
        UUID assignedId = createAmbulance(Capability.BLS, PICKUP_LAT, PICKUP_LON);
        jdbcTemplate.update(
        "UPDATE ambulance SET status = 'OFFERED', last_ping_at = ? WHERE id = ?",
        java.sql.Timestamp.from(clock.instant().minusSeconds(31)),
        offeredId);
        jdbcTemplate.update(
        "UPDATE ambulance SET status = 'ASSIGNED', last_ping_at = ? WHERE id = ?",
        java.sql.Timestamp.from(clock.instant().minusSeconds(31)),
        assignedId);

        assertThat(staleDetectionService.markStaleAmbulances()).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM ambulance WHERE id = ?", String.class, offeredId))
        .isEqualTo("OFFERED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM ambulance WHERE id = ?", String.class, assignedId))
        .isEqualTo("ASSIGNED");
    }

    @Test
    void trackReturnsRecordedPingsInTimestampOrderForReplay() {
        UUID tripId = createTrip(Severity.CRITICAL, Capability.BLS);
        UUID ambulanceId = createAmbulance(Capability.BLS, PICKUP_LAT, PICKUP_LON);
        jdbcTemplate.update("UPDATE trip SET ambulance_id = ? WHERE id = ?", ambulanceId, tripId);
        Instant first = clock.instant();
        Instant second = first.plusSeconds(5);
        insertHistoryPoint(ambulanceId, first, PICKUP_LAT, PICKUP_LON);
        insertHistoryPoint(ambulanceId, second, PICKUP_LAT + 0.001, PICKUP_LON + 0.001);

        assertThat(tripTrackingService.track(tripId))
                .extracting(TripTrackingService.TrackPoint::timestamp)
                .containsExactly(first, second);
    }

    @Test
    void illegalDriverTransitionIsAuditedBeforeReturningConflict() {
        UUID tripId = createTrip(Severity.CRITICAL, Capability.BLS);
        UUID ambulanceId = createAmbulance(Capability.BLS, PICKUP_LAT, PICKUP_LON);
        DispatchService.OfferDetails offer = dispatchService.dispatchNext(tripId);
        assertThat(offer).isNotNull();
        dispatchService.acceptOffer(offer.offerId(), ambulanceId);

        assertThatThrownBy(() ->
                        tripTrackingService.changeStatus(tripId, ambulanceId, TripStatus.COMPLETED))
                .isInstanceOf(com.ambutrack.api.domain.IllegalTripTransitionException.class);
        assertThat(jdbcTemplate.queryForObject(
                        """
                        SELECT count(*) FROM audit_log
                        WHERE resource = ? AND action = 'ILLEGAL_TRIP_TRANSITION'
                        """,
                        Integer.class,
                        tripId.toString()))
                .isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT status FROM trip WHERE id = ?", String.class, tripId))
                .isEqualTo(TripStatus.ASSIGNED.name());
    }

    private UUID createTrip(Severity severity, Capability capability) {
        UUID tripId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO trip (
                    id, status, severity, triage_source, pickup, patient_count,
                    required_capability, tracking_token_hash, token_expires_at,
                    idem_key, request_hash
                )
                VALUES (?, 'DISPATCHING', ?, 'RULES',
                    ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, 1, ?,
                    ?, ?, ?, 'integration-test')
                """,
                tripId,
                severity.name(),
                PICKUP_LON,
                PICKUP_LAT,
                capability.name(),
                new byte[32],
                java.sql.Timestamp.from(clock.instant().plus(Duration.ofHours(1))),
                UUID.randomUUID().toString());
        return tripId;
    }

    private UUID createAmbulance(Capability capability, double lat, double lon) {
        UUID ambulanceId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO ambulance (id, call_sign, capability, status, registered_at) "
                        + "VALUES (?, ?, ?, 'AVAILABLE', ?)",
                ambulanceId,
                "TEST-" + ambulanceId,
                capability.name(),
                java.sql.Timestamp.from(clock.instant()));
        redisTemplate.opsForHash().putAll(
                "amb:latest:" + ambulanceId,
                java.util.Map.of(
                        "lat", Double.toString(lat),
                        "lon", Double.toString(lon),
                        "speed", "0",
                        "heading", "0",
                        "ts", clock.instant().toString()));
        redisTemplate.opsForGeo().add(
                "amb:geo",
                new GeoLocation<>(ambulanceId.toString(), new Point(lon, lat)));
        return ambulanceId;
    }

    private void insertHistoryPoint(UUID ambulanceId, Instant timestamp, double lat, double lon) {
        jdbcTemplate.update(
                """
                INSERT INTO ambulance_location (
                    ambulance_id, ts, location, speed_kmh, heading, anomalous
                )
                VALUES (?, ?, ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, 20, 90, false)
                """,
                ambulanceId,
                java.sql.Timestamp.from(timestamp),
                lon,
                lat);
    }

    private void refreshAmbulanceLocations(List<UUID> ambulanceIds) {
        String timestamp = clock.instant().toString();
        for (UUID ambulanceId : ambulanceIds) {
            redisTemplate.opsForHash().put("amb:latest:" + ambulanceId, "ts", timestamp);
        }
    }

    private ResponseEntity<JsonNode> listTrips(String query, Role role) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(issueToken(role, null));
        return testRestTemplate.exchange(
                "/v1/trips" + query,
                HttpMethod.GET,
                new HttpEntity<>(headers),
                JsonNode.class);
    }

    private String issueToken(Role role, UUID ambulanceId) {
        return new JwtTokenService(jwtEncoder, Clock.systemUTC())
                .issue(role, ambulanceId)
                .accessToken();
    }

    @TestConfiguration
    static class TestClockConfiguration {
        @Bean
        @Primary
        TestClock dispatchTestClock() {
            return new TestClock();
        }
    }

    static class TestClock extends Clock {
        private final AtomicReference<Instant> instant =
                new AtomicReference<>(Instant.parse("2025-01-01T00:00:00Z"));

        void advance(Duration duration) {
            instant.updateAndGet(current -> current.plus(duration));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant.get();
        }
    }
}
