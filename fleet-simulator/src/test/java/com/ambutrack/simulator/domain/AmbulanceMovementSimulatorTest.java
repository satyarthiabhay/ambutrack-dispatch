package com.ambutrack.simulator.domain;

import com.ambutrack.simulator.config.FleetSimulatorConfig;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class AmbulanceMovementSimulatorTest {
    @Test
    void sameSeedProducesIdenticalFleetMovement() {
        AmbulanceMovementSimulator first = new AmbulanceMovementSimulator(
                new FleetSimulatorConfig(12, 3, 20, 42, 0.01, 0.001, "http://localhost:8080"));
        AmbulanceMovementSimulator second = new AmbulanceMovementSimulator(
                new FleetSimulatorConfig(12, 3, 20, 42, 0.01, 0.001, "http://localhost:8080"));

        List<SimulatedAmbulance> firstMovement = first.tick();
        List<SimulatedAmbulance> secondMovement = second.tick();

        assertThat(secondMovement).containsExactlyElementsOf(firstMovement);
        assertThat(first.tick()).containsExactlyElementsOf(second.tick());
    }

    @Test
    void rejectsInvalidArguments() {
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> FleetSimulatorConfig.parse(
                                new String[] {"--ambulances", "0"}))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> FleetSimulatorConfig.parse(
                                new String[] {"--unknown", "value"}))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void parsesAutoAcceptAndItsProbability() {
        FleetSimulatorConfig config = FleetSimulatorConfig.parse(new String[] {
            "--auto-accept", "--accept-probability", "0.65"
        });

        assertThat(config.autoAccept()).isTrue();
        assertThat(config.acceptProbability()).isEqualTo(0.65);
    }

    @Test
    void movementCanDriveTowardAnAcceptedPickup() {
        AmbulanceMovementSimulator simulator = new AmbulanceMovementSimulator(
                new FleetSimulatorConfig(1, 3, 20, 42, 0, 0, "http://localhost:8080"));
        SimulatedAmbulance initial = simulator.positions().get(0);

        SimulatedAmbulance moved = simulator.driveToward(java.util.Map.of(
                        initial.callSign(),
                        new AmbulanceMovementSimulator.Pickup(
                                initial.lat() + 0.001, initial.lon() + 0.001)))
                .get(0);

        assertThat(moved.lat()).isGreaterThan(initial.lat());
        assertThat(moved.lon()).isGreaterThan(initial.lon());
    }
}
