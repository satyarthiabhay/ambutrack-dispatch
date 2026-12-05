package com.ambutrack.api.infra.ambulance;

import static org.assertj.core.api.Assertions.assertThat;

import com.ambutrack.api.AbstractPostgresIntegrationTest;
import com.ambutrack.api.infra.security.JwtTokenService;
import com.ambutrack.api.domain.security.Role;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@Testcontainers
class KafkaPingIngestionIntegrationTest extends AbstractPostgresIntegrationTest {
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
    private JwtTokenService tokenService;

    private final UUID ambulanceId = UUID.randomUUID();

    @Test
    @Order(1)
    void acceptsValidPingsAndRejectsInvalidItemsIndividually() {
        String timestamp = java.time.Instant.now().toString();
        String body = """
                [
                  {"lat":12.97,"lon":77.59,"speedKmh":30,"heading":90,"timestamp":"%s"},
                  {"lat":95,"lon":77.59,"speedKmh":30,"heading":90,"timestamp":"%s"},
                  {"lat":12.97,"lon":77.59,"speedKmh":240,"heading":90,"timestamp":"%s"}
                ]
                """.formatted(timestamp, timestamp, timestamp);

        ResponseEntity<JsonNode> response = postPings(body);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getBody().path("accepted").asInt()).isEqualTo(1);
        assertThat(response.getBody().path("rejected").size()).isEqualTo(2);
        assertThat(response.getBody().path("rejected").get(0).path("index").asInt()).isEqualTo(1);
        assertThat(response.getBody().path("rejected").get(1).path("index").asInt()).isEqualTo(2);
    }

    @Test
    @Order(2)
    void returnsServiceUnavailableWhenKafkaStops() {
        KAFKA.stop();

        ResponseEntity<JsonNode> response = postPings("""
                [{"lat":12.97,"lon":77.59,"speedKmh":30,"heading":90,
                  "timestamp":"%s"}]
                """.formatted(java.time.Instant.now()));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getHeaders().getContentType())
                .isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
    }

    private ResponseEntity<JsonNode> postPings(String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(tokenService.issue(Role.DRIVER, ambulanceId).accessToken());
        return restTemplate.exchange(
                "/v1/ambulances/" + ambulanceId + "/pings",
                HttpMethod.POST,
                new HttpEntity<>(body, headers),
                JsonNode.class);
    }
}
