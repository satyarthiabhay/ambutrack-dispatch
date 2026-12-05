package com.ambutrack.api.infra.intake;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class TrackingTokenServiceTest {
    private final TrackingTokenService service =
            new TrackingTokenService("unit-test-tracking-secret-with-32-bytes");

    @Test
    void createsStableUrlSafe32ByteTokenForTripAndValidatesOnlyThatToken() {
        UUID tripId = UUID.randomUUID();

        byte[] first = service.createToken(tripId);
        byte[] repeated = service.createToken(tripId);
        String encoded = service.encode(first);

        assertThat(first).hasSize(32).containsExactly(repeated);
        assertThat(encoded).doesNotContain("=").matches("[A-Za-z0-9_-]+");
        assertThat(service.matches(encoded, service.hash(first))).isTrue();
        assertThat(service.matches("not-a-token", service.hash(first))).isFalse();
    }

    @Test
    void rejectsSecretsShorterThan32Bytes() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> new TrackingTokenService("too-short"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least 32 bytes");
    }
}
