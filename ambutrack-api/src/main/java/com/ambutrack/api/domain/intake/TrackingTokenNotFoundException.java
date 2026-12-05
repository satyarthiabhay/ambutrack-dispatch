package com.ambutrack.api.domain.intake;

public final class TrackingTokenNotFoundException extends RuntimeException {
    public TrackingTokenNotFoundException() {
        super("Trip not found");
    }
}
