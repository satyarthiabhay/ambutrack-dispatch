package com.ambutrack.common;

import java.time.Instant;
import java.util.UUID;

public record LocationPing(
        UUID ambulanceId,
        double lat,
        double lon,
        double speedKmh,
        double heading,
        Instant timestamp) {
}
