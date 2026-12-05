package com.ambutrack.api.infra.tracking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.ambutrack.api.AbstractPostgresIntegrationTest;
import com.ambutrack.api.domain.security.Role;
import com.ambutrack.api.infra.security.JwtTokenService;
import com.ambutrack.common.LocationPing;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@TestPropertySource(properties = "ambutrack.sse.kafka-listener-enabled=true")
@Testcontainers
class SseTrackingIntegrationTest extends AbstractPostgresIntegrationTest {
    @Container
    static final KafkaContainer KAFKA =
            new KafkaContainer(DockerImageName.parse("apache/kafka:3.8.0"));

    @DynamicPropertySource
    static void configureKafka(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private KafkaTemplate<Object, Object> kafkaTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private io.micrometer.core.instrument.MeterRegistry meterRegistry;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private KafkaListenerEndpointRegistry listenerRegistry;

    @BeforeEach
    void clearFixtures() {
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
    void reconnectStartsWithCurrentStateAndSseConsumerStreamsLiveLocation() throws Exception {
        JsonNode emergency = createEmergency();
        UUID tripId = UUID.fromString(emergency.path("tripId").asText());
        UUID ambulanceId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO ambulance (id, call_sign, capability, status)
                VALUES (?, ?, 'BLS', 'ASSIGNED')
                """,
                ambulanceId,
                "SSE-" + ambulanceId);
        jdbcTemplate.update(
                "UPDATE trip SET status = 'ASSIGNED', ambulance_id = ? WHERE id = ?",
                ambulanceId,
                tripId);
        String streamUrl = streamUrl(tripId, emergency.path("trackingToken").asText());

        JsonNode firstConnection = readEvent(streamUrl, "status");
        JsonNode reconnect = readEvent(streamUrl, "status");
        assertThat(firstConnection.path("status").asText()).isEqualTo("ASSIGNED");
        assertThat(reconnect.path("status").asText()).isEqualTo("ASSIGNED");

        double existingClients = meterRegistry.get("sse_clients").gauge().value();
        var executor = Executors.newSingleThreadExecutor();
        try {
            var liveEvent = executor.submit(() -> readEvent(streamUrl, "location"));
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(meterRegistry.get("sse_clients").gauge().value())
                            .isGreaterThan(existingClients));
            await().atMost(Duration.ofSeconds(10)).until(() ->
                    listenerRegistry.getListenerContainers().stream()
                            .filter(container ->
                                    "sse-broadcaster".equals(container.getGroupId()))
                            .anyMatch(container -> container.getAssignedPartitions() != null
                                    && !container.getAssignedPartitions().isEmpty()));
            kafkaTemplate.send(
                            "ambulance.locations",
                            ambulanceId.toString(),
                            new LocationPing(
                                    ambulanceId,
                                    12.972,
                                    77.595,
                                    25,
                                    90,
                                    Instant.now()))
                    .get(5, TimeUnit.SECONDS);

            JsonNode location = liveEvent.get(10, TimeUnit.SECONDS);
            assertThat(location.path("ambulanceId").asText()).isEqualTo(ambulanceId.toString());
            assertThat(location.path("lat").asDouble()).isEqualTo(12.972);
        } finally {
            executor.shutdownNow();
        }
    }

    private JsonNode createEmergency() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        headers.setBearerAuth(jwtTokenService.issue(Role.CALLER, null).accessToken());
        return restTemplate.postForObject(
                "/v1/emergencies",
                new HttpEntity<>(
                        """
                        {
                          "lat": 12.9716,
                          "lon": 77.5946,
                          "patientCount": 1,
                          "requiredCapability": "BLS",
                          "notes": "synthetic chest pain"
                        }
                        """,
                        headers),
                JsonNode.class);
    }

    private String streamUrl(UUID tripId, String token) {
        return "/v1/trips/" + tripId + "/stream?token="
                + java.net.URLEncoder.encode(token, StandardCharsets.UTF_8);
    }

    private JsonNode readEvent(String path, String requestedEvent) throws Exception {
        return restTemplate.getRestTemplate().execute(
                URI.create(restTemplate.getRootUri() + path),
                HttpMethod.GET,
                request -> request.getHeaders().setAccept(
                        java.util.List.of(MediaType.TEXT_EVENT_STREAM)),
                response -> {
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                            response.getBody(), StandardCharsets.UTF_8))) {
                        String event = "";
                        String line;
                        while ((line = reader.readLine()) != null) {
                            if (line.startsWith("event:")) {
                                event = line.substring("event:".length()).trim();
                            } else if (line.startsWith("data:")
                                    && event.equals(requestedEvent)) {
                                return objectMapper.readTree(
                                        line.substring("data:".length()).trim());
                            }
                        }
                        throw new IllegalStateException(
                                "SSE stream closed before " + requestedEvent + " event");
                    }
                });
    }

}
