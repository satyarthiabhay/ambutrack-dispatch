package com.ambutrack.api.domain;

public final class IllegalTripTransitionException extends IllegalStateException {
    private final TripStatus from;
    private final TripStatus to;

    public IllegalTripTransitionException(TripStatus from, TripStatus to) {
        super("Illegal trip status transition: " + from + " -> " + to);
        this.from = from;
        this.to = to;
    }

    public TripStatus from() {
        return from;
    }

    public TripStatus to() {
        return to;
    }
}
