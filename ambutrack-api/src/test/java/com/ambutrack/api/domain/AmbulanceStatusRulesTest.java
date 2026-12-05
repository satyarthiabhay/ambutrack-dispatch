package com.ambutrack.api.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class AmbulanceStatusRulesTest {
    @ParameterizedTest
    @MethodSource("legalTransitions")
    void acceptsEveryLegalTransition(AmbulanceStatus from, AmbulanceStatus to) {
        assertThat(AmbulanceStatusRules.transition(from, to)).isEqualTo(to);
    }

    @ParameterizedTest
    @MethodSource("illegalTransitions")
    void rejectsEveryIllegalTransition(AmbulanceStatus from, AmbulanceStatus to) {
        assertThatThrownBy(() -> AmbulanceStatusRules.transition(from, to))
                .isInstanceOf(IllegalAmbulanceStatusTransitionException.class)
                .hasMessageContaining(from.name())
                .hasMessageContaining(to.name());
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> legalTransitions() {
        return Stream.of(
                transition(AmbulanceStatus.AVAILABLE, AmbulanceStatus.OFFERED),
                transition(AmbulanceStatus.AVAILABLE, AmbulanceStatus.STALE),
                transition(AmbulanceStatus.AVAILABLE, AmbulanceStatus.OFFLINE),
                transition(AmbulanceStatus.OFFERED, AmbulanceStatus.AVAILABLE),
                transition(AmbulanceStatus.OFFERED, AmbulanceStatus.ASSIGNED),
                transition(AmbulanceStatus.OFFERED, AmbulanceStatus.STALE),
                transition(AmbulanceStatus.OFFERED, AmbulanceStatus.OFFLINE),
                transition(AmbulanceStatus.ASSIGNED, AmbulanceStatus.AVAILABLE),
                transition(AmbulanceStatus.ASSIGNED, AmbulanceStatus.STALE),
                transition(AmbulanceStatus.ASSIGNED, AmbulanceStatus.OFFLINE),
                transition(AmbulanceStatus.STALE, AmbulanceStatus.AVAILABLE),
                transition(AmbulanceStatus.STALE, AmbulanceStatus.OFFLINE),
                transition(AmbulanceStatus.OFFLINE, AmbulanceStatus.AVAILABLE));
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> illegalTransitions() {
        Set<String> legal = Set.of(
                "AVAILABLE:OFFERED", "AVAILABLE:STALE", "AVAILABLE:OFFLINE",
                "OFFERED:AVAILABLE", "OFFERED:ASSIGNED", "OFFERED:STALE", "OFFERED:OFFLINE",
                "ASSIGNED:AVAILABLE", "ASSIGNED:STALE", "ASSIGNED:OFFLINE",
                "STALE:AVAILABLE", "STALE:OFFLINE", "OFFLINE:AVAILABLE");

        return Stream.of(AmbulanceStatus.values())
                .flatMap(from -> Stream.of(AmbulanceStatus.values())
                        .filter(to -> !legal.contains(from + ":" + to))
                        .map(to -> transition(from, to)));
    }

    private static org.junit.jupiter.params.provider.Arguments transition(
            AmbulanceStatus from, AmbulanceStatus to) {
        return org.junit.jupiter.params.provider.Arguments.of(from, to);
    }
}
