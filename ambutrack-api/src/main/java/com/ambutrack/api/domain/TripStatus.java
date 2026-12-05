package com.ambutrack.api.domain;

public enum TripStatus {
    REQUESTED,
    DISPATCHING,
    ASSIGNED,
    EN_ROUTE_TO_PATIENT,
    ON_SCENE,
    TRANSPORTING,
    AT_HOSPITAL,
    COMPLETED,
    ESCALATED,
    CANCELLED;

    public boolean isTerminal() {
        return this == COMPLETED || this == CANCELLED;
    }
}
