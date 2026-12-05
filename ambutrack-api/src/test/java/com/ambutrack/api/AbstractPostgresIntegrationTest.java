package com.ambutrack.api;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.GenericContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
    "ambutrack.sse.kafka-listener-enabled=false",
    "ambutrack.dispatch.expiry-poll-ms=3600000",
    "ambutrack.dispatch.expiry-initial-delay-ms=3600000",
    "ambutrack.dispatch.retry-poll-ms=3600000",
    "ambutrack.dispatch.retry-initial-delay-ms=3600000",
    "ambutrack.stale-detection.poll-ms=3600000",
    "ambutrack.stale-detection.initial-delay-ms=3600000"
})
public abstract class AbstractPostgresIntegrationTest {
    protected static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>(
                    DockerImageName.parse("postgis/postgis:16-3.4")
                            .asCompatibleSubstituteFor("postgres"));

    @SuppressWarnings("resource")
    protected static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
                    .withExposedPorts(6379);

    static {
        POSTGRES.start();
        REDIS.start();
    }

    @DynamicPropertySource
    static void configureDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", REDIS::getFirstMappedPort);
        registry.add(
                "ambutrack.security.jwt-secret",
                () -> "integration-test-key-not-used-outside-tests");
        registry.add(
                "ambutrack.security.tracking-token-secret",
                () -> "tracking-test-key-never-use-outside-tests");
    }
}
