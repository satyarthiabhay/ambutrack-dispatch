package com.ambutrack.simulator.domain;

import java.util.List;
import java.util.Map;
import com.ambutrack.common.SeededFleetMovement;
import java.util.stream.Collectors;

import com.ambutrack.simulator.config.FleetSimulatorConfig;
public final class AmbulanceMovementSimulator {
    private final SeededFleetMovement movement;

    public AmbulanceMovementSimulator(FleetSimulatorConfig config) {
        this.movement = new SeededFleetMovement(
                config.ambulances(),
                config.citySizeKm(),
                config.seed(),
                config.noise(),
                config.jumpRate());
    }

    public List<SimulatedAmbulance> positions() {
        return movement.positions().stream().map(AmbulanceMovementSimulator::from).toList();
    }

    public List<SimulatedAmbulance> tick() {
        return movement.tick().stream().map(AmbulanceMovementSimulator::from).toList();
    }

    public List<SimulatedAmbulance> driveToward(Map<String, Pickup> targets) {
        Map<String, SeededFleetMovement.Target> sharedTargets = targets.entrySet().stream()
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        entry -> new SeededFleetMovement.Target(
                                entry.getValue().lat(), entry.getValue().lon())));
        return movement.driveToward(sharedTargets).stream()
                .map(AmbulanceMovementSimulator::from)
                .toList();
    }

    private static SimulatedAmbulance from(SeededFleetMovement.Position position) {
        return new SimulatedAmbulance(
                position.callSign(),
                position.lat(),
                position.lon(),
                position.speedKmh(),
                position.heading());
    }

    public record Pickup(double lat, double lon) {
    }

}
