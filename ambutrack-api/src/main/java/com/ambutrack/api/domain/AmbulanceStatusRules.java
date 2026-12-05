package com.ambutrack.api.domain;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class AmbulanceStatusRules {
    private static final Map<AmbulanceStatus, Set<AmbulanceStatus>> LEGAL_TRANSITIONS = Map.of(
            AmbulanceStatus.AVAILABLE, Set.of(
                    AmbulanceStatus.OFFERED, AmbulanceStatus.STALE, AmbulanceStatus.OFFLINE),
            AmbulanceStatus.OFFERED, Set.of(
                    AmbulanceStatus.AVAILABLE, AmbulanceStatus.ASSIGNED,
                    AmbulanceStatus.STALE, AmbulanceStatus.OFFLINE),
            AmbulanceStatus.ASSIGNED, Set.of(
                    AmbulanceStatus.AVAILABLE, AmbulanceStatus.STALE, AmbulanceStatus.OFFLINE),
            AmbulanceStatus.STALE, Set.of(
                    AmbulanceStatus.AVAILABLE, AmbulanceStatus.OFFLINE),
            AmbulanceStatus.OFFLINE, Set.of(AmbulanceStatus.AVAILABLE));

    private AmbulanceStatusRules() {
    }

    public static AmbulanceStatus transition(AmbulanceStatus from, AmbulanceStatus to) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (!LEGAL_TRANSITIONS.get(from).contains(to)) {
            throw new IllegalAmbulanceStatusTransitionException(from, to);
        }
        return to;
    }
}
