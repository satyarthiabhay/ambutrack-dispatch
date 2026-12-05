package com.ambutrack.api.infra.ambulance;

import static org.assertj.core.api.Assertions.assertThat;

import com.ambutrack.api.AbstractPostgresIntegrationTest;
import com.ambutrack.api.infra.security.JwtTokenService;
import com.ambutrack.api.domain.security.Role;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

class AmbulanceRegistrationIntegrationTest extends AbstractPostgresIntegrationTest {
    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JwtTokenService tokenService;

    @Test
    void dispatcherCanRegisterAmbulanceIdempotently() {
        String callSign = "TEST-" + UUID.randomUUID();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(tokenService.issue(Role.DISPATCHER, null).accessToken());
        HttpEntity<String> request = new HttpEntity<>(
                "{\"capability\":\"BLS\"}", headers);

        ResponseEntity<JsonNode> first = restTemplate.exchange(
                "/v1/ambulances/" + callSign, HttpMethod.PUT, request, JsonNode.class);
        ResponseEntity<JsonNode> replay = restTemplate.exchange(
                "/v1/ambulances/" + callSign, HttpMethod.PUT, request, JsonNode.class);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replay.getBody().path("ambulanceId").asText())
                .isEqualTo(first.getBody().path("ambulanceId").asText());
        assertThat(first.getBody().path("status").asText()).isEqualTo("AVAILABLE");
    }
}
