package com.ambutrack.api.infra.intake;

import com.ambutrack.api.domain.intake.TrackingTokenNotFoundException;
import com.ambutrack.api.domain.security.Role;
import com.ambutrack.api.infra.security.JwtTokenService;
import static org.assertj.core.api.Assertions.assertThat;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.ambutrack.api.AbstractPostgresIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

class EmergencyIntakeIntegrationTest extends AbstractPostgresIntegrationTest {
    private static final String REQUEST_BODY =
            """
            {
              "lat": 12.9716,
              "lon": 77.5946,
              "patientCount": 1,
              "requiredCapability": "BLS",
              "notes": "caller reports chest pain"
            }
            """;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Test
    void createsDispatchingTripAndPersistsOnlyTokenHash() throws Exception {
        String key = UUID.randomUUID().toString();

        ResponseEntity<JsonNode> response = postEmergency(key, REQUEST_BODY);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode body = response.getBody();
        assertThat(body).isNotNull();
        assertThat(body.path("status").asText()).isEqualTo("DISPATCHING");
        assertThat(body.path("severity").asText()).isEqualTo("CRITICAL");
        assertThat(body.path("triageSource").asText()).isEqualTo("RULES");
        assertThat(body.path("assignedAmbulanceId").isNull()).isTrue();
        assertThat(body.path("etaSeconds").isNull()).isTrue();

        byte[] rawToken = Base64.getUrlDecoder().decode(body.path("trackingToken").asText());
        assertThat(rawToken).hasSize(32);
        byte[] storedHash = jdbcTemplate.queryForObject(
                "SELECT tracking_token_hash FROM trip WHERE idem_key = ?",
                (result, row) -> result.getBytes(1),
                key);
        assertThat(storedHash).containsExactly(
                MessageDigest.getInstance("SHA-256").digest(rawToken));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM trip WHERE idem_key = ?", String.class, key))
                .isEqualTo("DISPATCHING");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT source FROM trip_triage WHERE trip_id = "
                        + "(SELECT id FROM trip WHERE idem_key = ?)",
                String.class,
                key))
                .isEqualTo("RULES");
    }

    @Test
    void replaysSameResponseForSameIdempotencyKeyAndBody() {
        String key = UUID.randomUUID().toString();

        ResponseEntity<JsonNode> first = postEmergency(key, REQUEST_BODY);
        ResponseEntity<JsonNode> replay = postEmergency(key, REQUEST_BODY);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replay.getBody()).isEqualTo(first.getBody());
        assertThat(countTrips(key)).isEqualTo(1);
    }

    @Test
    void refusesToReplayExpiredTrackingToken() {
        String key = UUID.randomUUID().toString();
        ResponseEntity<JsonNode> created = postEmergency(key, REQUEST_BODY);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        jdbcTemplate.update(
                "UPDATE trip SET token_expires_at = now() - interval '1 second' "
                        + "WHERE idem_key = ?",
                key);

        ResponseEntity<JsonNode> replay = postEmergency(key, REQUEST_BODY);

        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.GONE);
        assertThat(countTrips(key)).isEqualTo(1);
    }

    @Test
    void rejectsReuseOfIdempotencyKeyWithDifferentBody() {
        String key = UUID.randomUUID().toString();
        postEmergency(key, REQUEST_BODY);

        ResponseEntity<JsonNode> conflict =
                postEmergency(key, REQUEST_BODY.replace("\"patientCount\": 1", "\"patientCount\": 2"));

        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(conflict.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(countTrips(key)).isEqualTo(1);
    }

    @Test
    void rejectsInvalidCoordinatesAndMissingIdempotencyKey() {
        ResponseEntity<JsonNode> invalidCoordinates = postEmergency(
                UUID.randomUUID().toString(),
                REQUEST_BODY.replace("12.9716", "91.0"));
        ResponseEntity<JsonNode> missingKey = postEmergency(null, REQUEST_BODY);

        assertThat(invalidCoordinates.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(invalidCoordinates.getHeaders().getContentType())
                .isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(missingKey.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(missingKey.getHeaders().getContentType())
                .isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
    }

    @Test
    void callerSeverityCannotBeDowngradedByRules() {
        String key = UUID.randomUUID().toString();
        String body = REQUEST_BODY.replace(
                "\"patientCount\": 1,", "\"severity\": \"CRITICAL\",\n  \"patientCount\": 1,")
                .replace("chest pain", "minor discomfort");

        ResponseEntity<JsonNode> response = postEmergency(key, body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody().path("severity").asText()).isEqualTo("CRITICAL");
    }

    @Test
    void invalidTrackingTokensHaveTheSameNotFoundResponse() {
        String key = UUID.randomUUID().toString();
        JsonNode created = postEmergency(key, REQUEST_BODY).getBody();
        UUID tripId = UUID.fromString(created.path("tripId").asText());
        String token = created.path("trackingToken").asText();
        UUID unknownTripId = UUID.randomUUID();

        assertThat(emergencyIntakeService().isValidTrackingToken(tripId, token)).isTrue();
        assertThat(emergencyIntakeService().isValidTrackingToken(
                UUID.randomUUID(), token)).isFalse();
        assertNotFoundSame(
                () -> emergencyIntakeService().requireValidTrackingToken(tripId, "wrong"),
                () -> emergencyIntakeService().requireValidTrackingToken(unknownTripId, token));

        jdbcTemplate.update(
                "UPDATE trip SET token_expires_at = now() - interval '1 second' WHERE id = ?",
                tripId);
        assertNotFoundSame(
                () -> emergencyIntakeService().requireValidTrackingToken(tripId, token),
                () -> emergencyIntakeService().requireValidTrackingToken(unknownTripId, token));
    }

    @Test
    void concurrentRequestsWithSameKeyCreateExactlyOneTripAndSameToken() throws Exception {
        String key = UUID.randomUUID().toString();
        int requestCount = 8;
        ExecutorService executor = Executors.newFixedThreadPool(requestCount);
        CountDownLatch ready = new CountDownLatch(requestCount);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<JsonNode>>> responses = new ArrayList<>();

        try {
            for (int i = 0; i < requestCount; i++) {
                responses.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return postEmergency(key, REQUEST_BODY);
                }));
            }
            ready.await();
            start.countDown();

            List<ResponseEntity<JsonNode>> results = new ArrayList<>();
            for (Future<ResponseEntity<JsonNode>> response : responses) {
                results.add(response.get());
            }

            assertThat(results.stream().filter(r -> r.getStatusCode() == HttpStatus.CREATED))
                    .hasSize(1);
            assertThat(results.stream().filter(r -> r.getStatusCode() == HttpStatus.OK))
                    .hasSize(requestCount - 1);
            assertThat(results.stream().map(ResponseEntity::getBody).distinct()).hasSize(1);
            assertThat(countTrips(key)).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    private ResponseEntity<JsonNode> postEmergency(String idempotencyKey, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(jwtTokenService.issue(Role.CALLER, null).accessToken());
        if (idempotencyKey != null) {
            headers.set("Idempotency-Key", idempotencyKey);
        }
        return restTemplate.exchange(
                "/v1/emergencies",
                HttpMethod.POST,
                new HttpEntity<>(body, headers),
                JsonNode.class);
    }

    @Autowired
    private EmergencyIntakeService intakeService;

    private EmergencyIntakeService emergencyIntakeService() {
        return intakeService;
    }

    private void assertNotFoundSame(Runnable first, Runnable second) {
        org.assertj.core.api.ThrowableAssert.ThrowingCallable firstCall = first::run;
        org.assertj.core.api.ThrowableAssert.ThrowingCallable secondCall = second::run;
        org.assertj.core.api.Assertions.assertThatThrownBy(firstCall)
                .isInstanceOf(TrackingTokenNotFoundException.class)
                .hasMessage("Trip not found");
        org.assertj.core.api.Assertions.assertThatThrownBy(secondCall)
                .isInstanceOf(TrackingTokenNotFoundException.class)
                .hasMessage("Trip not found");
    }

    private int countTrips(String idempotencyKey) {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM trip WHERE idem_key = ?", Integer.class, idempotencyKey);
    }
}
