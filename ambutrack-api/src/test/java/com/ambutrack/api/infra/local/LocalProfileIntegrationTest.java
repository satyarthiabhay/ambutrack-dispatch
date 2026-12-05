package com.ambutrack.api.infra.local;

import static org.assertj.core.api.Assertions.assertThat;

import com.ambutrack.api.AbstractPostgresIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

@ActiveProfiles("local")
@TestPropertySource(properties = "ambutrack.local.simulation.enabled=false")
class LocalProfileIntegrationTest extends AbstractPostgresIntegrationTest {
    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @MockitoBean
    private KafkaAdmin kafkaAdmin;

    @Test
    void seedsThreeDemoUsersAndTwentyFiveAmbulances() {
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM app_user WHERE username LIKE 'demo-%'",
                        Integer.class))
                .isEqualTo(3);
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM ambulance WHERE call_sign LIKE 'AMB-%'",
                        Integer.class))
                .isEqualTo(25);
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM ambulance WHERE call_sign LIKE 'AMB-%' "
                                + "AND capability = 'ALS'",
                        Integer.class))
                .isGreaterThan(0);

        assertThat(login("demo-caller", "demo123").get("role").asText()).isEqualTo("CALLER");
        assertThat(login("demo-dispatcher", "demo123").get("role").asText())
                .isEqualTo("DISPATCHER");
        assertThat(login("demo-driver", "demo123").get("role").asText()).isEqualTo("DRIVER");
    }

    @Test
    void registersDriverWithAnOwnedAmbulanceAndIssuesJwt() {
        ResponseEntity<JsonNode> response = post(
                "/v1/auth/register",
                Map.of(
                        "username", "new-driver",
                        "password", "safepass123",
                        "role", "DRIVER",
                        "callSign", "NEW-DRIVER-1",
                        "capability", "ALS"),
                null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode body = response.getBody();
        assertThat(body.get("accessToken").asText()).isNotBlank();
        assertThat(body.get("ambulanceId").asText()).isNotBlank();
        assertThat(body.get("callSign").asText()).isEqualTo("NEW-DRIVER-1");

        JsonNode login = login("new-driver", "safepass123");
        assertThat(login.get("ambulanceId").asText()).isEqualTo(body.get("ambulanceId").asText());
    }

    @Test
    void localRolesProtectDispatcherRoutesAndWrongPasswordsAreUnauthorized() {
        JsonNode dispatcher = login("demo-dispatcher", "demo123");
        JsonNode caller = login("demo-caller", "demo123");

        assertThat(get("/v1/trips", dispatcher.get("accessToken").asText()).getStatusCode())
                .isEqualTo(HttpStatus.OK);
        assertThat(get("/v1/trips", caller.get("accessToken").asText()).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(post(
                        "/v1/auth/login",
                        Map.of("username", "demo-caller", "password", "wrong-password"),
                        null)
                        .getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void onlyCallerTokensCanCreateEmergenciesLocally() {
        JsonNode caller = login("demo-caller", "demo123");
        JsonNode driver = login("demo-driver", "demo123");
        Map<String, Object> body = Map.of(
                "lat", 12.9726,
                "lon", 77.5956,
                "severity", "CRITICAL",
                "patientCount", 1,
                "requiredCapability", "ALS",
                "notes", "Local profile auth check");

        ResponseEntity<JsonNode> callerResponse =
                postEmergency(body, caller.get("accessToken").asText(), "caller-request-1");
        assertThat(callerResponse.getStatusCode())
                .as("Caller response: %s", callerResponse.getBody())
                .isEqualTo(HttpStatus.CREATED);
        assertThat(postEmergency(body, driver.get("accessToken").asText(), "driver-request-1")
                        .getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void driverCanTakeItsOwnSeededAmbulanceOffline() {
        JsonNode driver = login("demo-driver", "demo123");
        String ambulanceId = driver.get("ambulanceId").asText();
        assertThat(redisTemplate.opsForGeo().position("amb:geo", ambulanceId).get(0))
                .isNotNull();

        assertThat(post(
                        "/v1/demo/offline",
                        Map.of(),
                        driver.get("accessToken").asText())
                        .getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);

        assertThat(redisTemplate.opsForGeo().position("amb:geo", ambulanceId).get(0))
                .isNull();
    }

    @Test
    void localProfileDoesNotExposeDevTokenAndResetPreservesAccounts() {
        assertThat(post(
                        "/dev/token",
                        Map.of("role", "DISPATCHER"),
                        null)
                        .getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);

        JsonNode caller = login("demo-caller", "demo123");
        assertThat(post(
                        "/v1/demo/reset",
                        Map.of(),
                        caller.get("accessToken").asText())
                        .getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        JsonNode dispatcher = login("demo-dispatcher", "demo123");
        jdbcTemplate.update(
                "UPDATE ambulance SET capability = 'BLS' WHERE call_sign = 'AMB-0001'");
        assertThat(post(
                        "/v1/demo/reset",
                        Map.of(),
                        dispatcher.get("accessToken").asText())
                        .getStatusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT capability FROM ambulance WHERE call_sign = 'AMB-0001'",
                        String.class))
                .isEqualTo("ALS");
        assertThat(jdbcTemplate.queryForObject(
                        "SELECT count(*) FROM app_user WHERE username LIKE 'demo-%'",
                        Integer.class))
                .isEqualTo(3);
    }

    private JsonNode login(String username, String password) {
        ResponseEntity<JsonNode> response = post(
                "/v1/auth/login",
                Map.of("username", username, "password", password),
                null);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return response.getBody();
    }

    private ResponseEntity<JsonNode> get(String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return restTemplate.exchange(
                path,
                HttpMethod.GET,
                new HttpEntity<>(headers),
                JsonNode.class);
    }

    private ResponseEntity<JsonNode> post(String path, Object body, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return restTemplate.exchange(
                path,
                HttpMethod.POST,
                new HttpEntity<>(body, headers),
                JsonNode.class);
    }

    private ResponseEntity<JsonNode> postEmergency(Object body, String token, String key) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(token);
        headers.set("Idempotency-Key", key);
        return restTemplate.exchange(
                "/v1/emergencies",
                HttpMethod.POST,
                new HttpEntity<>(body, headers),
                JsonNode.class);
    }
}
