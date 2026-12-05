package com.ambutrack.processor.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.ambutrack.common.LocationPing;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class LocationProcessorIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("postgis/postgis:16-3.4")
                    .asCompatibleSubstituteFor("postgres"));

    @Container
    static final KafkaContainer KAFKA =
            new KafkaContainer(DockerImageName.parse("apache/kafka:3.8.0"));

    @Container
    @SuppressWarnings("resource")
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
                    .withExposedPorts(6379);

    @DynamicPropertySource
    static void configureInfrastructure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", REDIS::getFirstMappedPort);
        registry.add("spring.flyway.enabled", () -> false);
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private KafkaTemplate<Object, Object> kafkaTemplate;

    @Autowired
    private ConsumerFactory<String, LocationPing> consumerFactory;

    @Autowired
    private LocationHistoryWriter historyWriter;

    @Autowired
    private KafkaListenerEndpointRegistry listenerRegistry;

    @BeforeEach
    void createProcessorSchema() {
        jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS postgis");
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS ambulance (
                    id uuid PRIMARY KEY,
                    call_sign text NOT NULL UNIQUE,
                    capability text NOT NULL,
                    status text NOT NULL,
                    last_ping_at timestamptz,
                    version bigint NOT NULL DEFAULT 0
                )
                """);
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS ambulance_location (
                    ambulance_id uuid NOT NULL REFERENCES ambulance(id),
                    ts timestamptz NOT NULL,
                    location geography(Point,4326) NOT NULL,
                    speed_kmh double precision NOT NULL,
                    heading double precision NOT NULL,
                    anomalous boolean NOT NULL DEFAULT false,
                    PRIMARY KEY (ambulance_id, ts)
                )
                """);
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS trip (
                    id uuid PRIMARY KEY,
                    ambulance_id uuid,
                    status text NOT NULL
                )
                """);
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS offer (
                    id uuid PRIMARY KEY,
                    ambulance_id uuid NOT NULL,
                    status text NOT NULL,
                    expires_at timestamptz NOT NULL
                )
                """);
    }

    @Test
    void gpsJumpIsPersistedAsAnomalousAndDoesNotMoveRedisLatest() throws Exception {
        UUID ambulanceId = createAmbulance();
        Instant firstTime = Instant.parse("2026-01-01T10:00:00Z");
        send(new LocationPing(ambulanceId, 12.9716, 77.5946, 0, 0, firstTime));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(
                () -> assertThat(redisHash(ambulanceId).get("ts")).isEqualTo(firstTime.toString()));

        send(new LocationPing(
                ambulanceId, 13.4216, 77.5946, 0, 0, firstTime.plusSeconds(10)));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(
                () -> assertThat(historyCount(ambulanceId)).isEqualTo(2));
        assertThat(redisHash(ambulanceId).get("lat")).isEqualTo("12.9716");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT anomalous FROM ambulance_location WHERE ambulance_id = ? AND ts = ?",
                Boolean.class,
                ambulanceId,
                java.sql.Timestamp.from(firstTime.plusSeconds(10))))
                .isTrue();
    }

    @Test
    void olderPingIsStoredButNeverOverwritesRedisLatest() throws Exception {
        UUID ambulanceId = createAmbulance();
        Instant latestTime = Instant.parse("2026-02-01T10:00:00Z");
        send(new LocationPing(ambulanceId, 12.98, 77.60, 20, 90, latestTime));
        await().atMost(Duration.ofSeconds(10)).untilAsserted(
                () -> assertThat(redisHash(ambulanceId).get("ts")).isEqualTo(latestTime.toString()));

        send(new LocationPing(
                ambulanceId, 12.97, 77.59, 20, 90, latestTime.minusSeconds(10)));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(
                () -> assertThat(historyCount(ambulanceId)).isEqualTo(2));
        assertThat(redisHash(ambulanceId).get("ts")).isEqualTo(latestTime.toString());
        assertThat(redisHash(ambulanceId).get("lat")).isEqualTo("12.98");
    }

    @Test
    void redeliveredLocationDoesNotCreateDuplicateHistoryRows() throws Exception {
        UUID ambulanceId = createAmbulance();
        LocationPing ping = new LocationPing(
                ambulanceId,
                12.9716,
                77.5946,
                20,
                90,
                Instant.parse("2026-03-01T10:00:00Z"));

        send(ping);
        send(ping);

        await().atMost(Duration.ofSeconds(10)).untilAsserted(
                () -> assertThat(historyCount(ambulanceId)).isEqualTo(1));
    }

    @Test
    void validPingRefreshesLastPingAndReturnsStaleAmbulanceToAvailable() throws Exception {
        UUID ambulanceId = createAmbulance();
        jdbcTemplate.update("UPDATE ambulance SET status = 'STALE' WHERE id = ?", ambulanceId);
        Instant timestamp = Instant.parse("2026-03-15T10:00:00Z");

        send(new LocationPing(ambulanceId, 12.9716, 77.5946, 20, 90, timestamp));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(historyCount(ambulanceId)).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject(
                            "SELECT status FROM ambulance WHERE id = ?", String.class, ambulanceId))
                    .isEqualTo("AVAILABLE");
            assertThat(jdbcTemplate.queryForObject(
                            "SELECT last_ping_at FROM ambulance WHERE id = ?",
                            java.sql.Timestamp.class,
                            ambulanceId)
                    .toInstant()).isEqualTo(timestamp);
        });
    }

    @Test
    void validPingRestoresStaleAmbulanceWithPendingOfferToOffered() throws Exception {
        UUID ambulanceId = createAmbulance();
        jdbcTemplate.update("UPDATE ambulance SET status = 'STALE' WHERE id = ?", ambulanceId);
        jdbcTemplate.update(
                "INSERT INTO offer (id, ambulance_id, status, expires_at) "
                        + "VALUES (?, ?, 'PENDING', CURRENT_TIMESTAMP + interval '1 minute')",
                UUID.randomUUID(),
                ambulanceId);

        send(new LocationPing(
                ambulanceId, 12.9716, 77.5946, 20, 90, Instant.now()));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject(
                                "SELECT status FROM ambulance WHERE id = ?",
                                String.class,
                                ambulanceId))
                        .isEqualTo("OFFERED"));
    }

    @Test
    void validPingRestoresStaleAmbulanceWithActiveTripToAssigned() throws Exception {
        UUID ambulanceId = createAmbulance();
        jdbcTemplate.update("UPDATE ambulance SET status = 'STALE' WHERE id = ?", ambulanceId);
        jdbcTemplate.update(
                "INSERT INTO trip (id, ambulance_id, status) VALUES (?, ?, 'EN_ROUTE_TO_PATIENT')",
                UUID.randomUUID(),
                ambulanceId);

        send(new LocationPing(
                ambulanceId, 12.9716, 77.5946, 20, 90, Instant.now()));

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(jdbcTemplate.queryForObject(
                                "SELECT status FROM ambulance WHERE id = ?",
                                String.class,
                                ambulanceId))
                        .isEqualTo("ASSIGNED"));
    }

    @Test
    void recoveryAfterDatabaseWriteBeforeOffsetCommitReplaysBatchWithoutDuplicates()
            throws Exception {
        UUID ambulanceId = createAmbulance();
        Instant firstTimestamp = Instant.parse("2026-04-01T10:00:00Z");
        Set<Instant> expectedTimestamps =
                Set.of(firstTimestamp, firstTimestamp.plusSeconds(1));
        MessageListenerContainer listener = listenerRegistry.getListenerContainers().stream()
                .filter(container -> "history-writer".equals(container.getGroupId()))
                .findFirst()
                .orElseThrow();
        assertThat(listener.isRunning()).isTrue();
        listener.stop();

        try {
            try (Consumer<String, LocationPing> firstDelivery =
                    consumerFactory.createConsumer("history-writer", "crash-before-ack")) {
                firstDelivery.subscribe(List.of("ambulance.locations"));
                send(new LocationPing(
                        ambulanceId, 12.9716, 77.5946, 20, 90, firstTimestamp));
                send(new LocationPing(
                        ambulanceId,
                        12.9720,
                        77.5950,
                        20,
                        90,
                        firstTimestamp.plusSeconds(1)));

                var firstBatch =
                        receivePings(firstDelivery, ambulanceId, expectedTimestamps);
                assertThat(timestampsFor(firstBatch, ambulanceId))
                        .containsAll(expectedTimestamps);
                historyWriter.persistBatch(firstBatch);
            }

            try (Consumer<String, LocationPing> redelivery =
                    consumerFactory.createConsumer("history-writer", "recovered-consumer")) {
                redelivery.subscribe(List.of("ambulance.locations"));
                var replayedBatch =
                        receivePings(redelivery, ambulanceId, expectedTimestamps);
                assertThat(timestampsFor(replayedBatch, ambulanceId))
                        .containsAll(expectedTimestamps);

                historyWriter.persistBatch(replayedBatch);
                redelivery.commitSync();
            }

            assertThat(historyCount(ambulanceId)).isEqualTo(2);
        } finally {
            listener.start();
        }
    }

    private UUID createAmbulance() {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO ambulance (id, call_sign, capability, status) VALUES (?, ?, ?, ?)",
                id,
                "TEST-" + id,
                "BLS",
                "AVAILABLE");
        return id;
    }

    private void send(LocationPing ping) throws Exception {
        kafkaTemplate.send("ambulance.locations", ping.ambulanceId().toString(), ping)
                .get(5, TimeUnit.SECONDS);
    }

    private List<LocationPing> receivePings(
            Consumer<String, LocationPing> consumer,
            UUID ambulanceId,
            Set<Instant> expectedTimestamps) {
        ArrayList<LocationPing> pings = new ArrayList<>();
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!timestampsFor(pings, ambulanceId).containsAll(expectedTimestamps)
                && System.nanoTime() < deadline) {
            ConsumerRecords<String, LocationPing> records = consumer.poll(Duration.ofMillis(200));
            for (ConsumerRecord<String, LocationPing> record : records) {
                pings.add(record.value());
            }
        }
        assertThat(timestampsFor(pings, ambulanceId)).containsAll(expectedTimestamps);
        return pings;
    }

    private Set<Instant> timestampsFor(List<LocationPing> pings, UUID ambulanceId) {
        return pings.stream()
                .filter(ping -> ping.ambulanceId().equals(ambulanceId))
                .map(LocationPing::timestamp)
                .collect(Collectors.toSet());
    }

    private java.util.Map<Object, Object> redisHash(UUID ambulanceId) {
        return redisTemplate.opsForHash().entries("amb:latest:" + ambulanceId);
    }

    private int historyCount(UUID ambulanceId) {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM ambulance_location WHERE ambulance_id = ?",
                Integer.class,
                ambulanceId);
    }
}
