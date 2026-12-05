package com.ambutrack.api.domain;

public final class IllegalAmbulanceStatusTransitionException extends IllegalStateException {
    private final AmbulanceStatus from;
    private final AmbulanceStatus to;

    public IllegalAmbulanceStatusTransitionException(AmbulanceStatus from, AmbulanceStatus to) {
        super("Illegal ambulance status transition: " + from + " -> " + to);
        this.from = from;
        this.to = to;
    }

    public AmbulanceStatus from() {
        return from;
    }

    public AmbulanceStatus to() {
        return to;
    }
}
