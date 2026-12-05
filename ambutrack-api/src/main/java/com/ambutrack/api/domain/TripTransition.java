package com.ambutrack.api.domain;

import java.time.Instant;
import java.util.Objects;

public record TripTransition(TripStatus from, TripStatus to, Instant occurredAt) {
    public TripTransition {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
