package com.ambutrack.api.domain;

import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class TripStateMachine {
    private static final Map<TripStatus, Set<TripStatus>> LEGAL_TRANSITIONS = Map.of(
            TripStatus.REQUESTED, Set.of(TripStatus.DISPATCHING, TripStatus.CANCELLED),
            TripStatus.DISPATCHING, Set.of(
                    TripStatus.ASSIGNED, TripStatus.ESCALATED, TripStatus.CANCELLED),
            TripStatus.ASSIGNED, Set.of(
                    TripStatus.EN_ROUTE_TO_PATIENT, TripStatus.CANCELLED),
            TripStatus.EN_ROUTE_TO_PATIENT, Set.of(
                    TripStatus.ON_SCENE, TripStatus.CANCELLED),
            TripStatus.ON_SCENE, Set.of(TripStatus.TRANSPORTING, TripStatus.CANCELLED),
            TripStatus.TRANSPORTING, Set.of(
                    TripStatus.AT_HOSPITAL, TripStatus.CANCELLED),
            TripStatus.AT_HOSPITAL, Set.of(TripStatus.COMPLETED, TripStatus.CANCELLED),
            TripStatus.ESCALATED, Set.of(TripStatus.CANCELLED),
            TripStatus.COMPLETED, Set.of(),
            TripStatus.CANCELLED, Set.of());

    private final Clock clock;

    public TripStateMachine(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public TripTransition transition(TripStatus from, TripStatus to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (!LEGAL_TRANSITIONS.get(from).contains(to)) {
            throw new IllegalTripTransitionException(from, to);
        }
        return new TripTransition(from, to, clock.instant());
    }
}
