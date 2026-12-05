package com.ambutrack.api.api.ambulance;

import java.time.Instant;

public record PingRequest(
        Double lat, Double lon, Double speedKmh, Double heading, Instant timestamp) {
}
