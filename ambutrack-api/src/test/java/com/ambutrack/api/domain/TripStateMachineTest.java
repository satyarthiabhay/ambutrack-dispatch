package com.ambutrack.api.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.Test;

class TripStateMachineTest {
    private static final Instant NOW = Instant.parse("2026-01-02T03:04:05Z");
    private final TripStateMachine stateMachine =
            new TripStateMachine(Clock.fixed(NOW, ZoneOffset.UTC));

    @ParameterizedTest
    @MethodSource("legalTransitions")
    void acceptsEveryLegalTransition(TripStatus from, TripStatus to) {
        TripTransition transition = stateMachine.transition(from, to);

        assertThat(transition.from()).isEqualTo(from);
        assertThat(transition.to()).isEqualTo(to);
        assertThat(transition.occurredAt()).isEqualTo(NOW);
    }

    @ParameterizedTest
    @MethodSource("illegalTransitions")
    void rejectsEveryIllegalTransition(TripStatus from, TripStatus to) {
        assertThatThrownBy(() -> stateMachine.transition(from, to))
                .isInstanceOf(IllegalTripTransitionException.class)
                .hasMessageContaining(from.name())
                .hasMessageContaining(to.name());
    }

    @Test
    void terminalTripsCannotTransitionFurther() {
        assertThat(TripStatus.COMPLETED.isTerminal()).isTrue();
        assertThat(TripStatus.CANCELLED.isTerminal()).isTrue();
        assertThat(TripStatus.ESCALATED.isTerminal()).isFalse();
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> legalTransitions() {
        return Stream.of(
                transition(TripStatus.REQUESTED, TripStatus.DISPATCHING),
                transition(TripStatus.REQUESTED, TripStatus.CANCELLED),
                transition(TripStatus.DISPATCHING, TripStatus.ASSIGNED),
                transition(TripStatus.DISPATCHING, TripStatus.ESCALATED),
                transition(TripStatus.DISPATCHING, TripStatus.CANCELLED),
                transition(TripStatus.ASSIGNED, TripStatus.EN_ROUTE_TO_PATIENT),
                transition(TripStatus.ASSIGNED, TripStatus.CANCELLED),
                transition(TripStatus.EN_ROUTE_TO_PATIENT, TripStatus.ON_SCENE),
                transition(TripStatus.EN_ROUTE_TO_PATIENT, TripStatus.CANCELLED),
                transition(TripStatus.ON_SCENE, TripStatus.TRANSPORTING),
                transition(TripStatus.ON_SCENE, TripStatus.CANCELLED),
                transition(TripStatus.TRANSPORTING, TripStatus.AT_HOSPITAL),
                transition(TripStatus.TRANSPORTING, TripStatus.CANCELLED),
                transition(TripStatus.AT_HOSPITAL, TripStatus.COMPLETED),
                transition(TripStatus.AT_HOSPITAL, TripStatus.CANCELLED),
                transition(TripStatus.ESCALATED, TripStatus.CANCELLED));
    }

    static Stream<org.junit.jupiter.params.provider.Arguments> illegalTransitions() {
        Set<String> legal = Set.of(
                "REQUESTED:DISPATCHING", "REQUESTED:CANCELLED",
                "DISPATCHING:ASSIGNED", "DISPATCHING:ESCALATED", "DISPATCHING:CANCELLED",
                "ASSIGNED:EN_ROUTE_TO_PATIENT", "ASSIGNED:CANCELLED",
                "EN_ROUTE_TO_PATIENT:ON_SCENE", "EN_ROUTE_TO_PATIENT:CANCELLED",
                "ON_SCENE:TRANSPORTING", "ON_SCENE:CANCELLED",
                "TRANSPORTING:AT_HOSPITAL", "TRANSPORTING:CANCELLED",
                "AT_HOSPITAL:COMPLETED", "AT_HOSPITAL:CANCELLED",
                "ESCALATED:CANCELLED");

        return Stream.of(TripStatus.values())
                .flatMap(from -> Stream.of(TripStatus.values())
                        .filter(to -> !legal.contains(from + ":" + to))
                        .map(to -> transition(from, to)));
    }

    private static org.junit.jupiter.params.provider.Arguments transition(
            TripStatus from, TripStatus to) {
        return org.junit.jupiter.params.provider.Arguments.of(from, to);
    }
}
