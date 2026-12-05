package com.ambutrack.simulator;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.util.List;
import java.util.Random;

import com.ambutrack.simulator.config.FleetSimulatorConfig;
import com.ambutrack.simulator.domain.AmbulanceMovementSimulator;
import com.ambutrack.simulator.domain.SimulatedAmbulance;
import com.ambutrack.simulator.infra.AmbuTrackSimulatorClient;
import com.ambutrack.simulator.infra.AutoAcceptCoordinator;
public final class FleetSimulatorApplication {
    private FleetSimulatorApplication() {
    }

    public static void main(String[] args) throws Exception {
        FleetSimulatorConfig config = FleetSimulatorConfig.parse(args);
        AmbulanceMovementSimulator movementSimulator =
                new AmbulanceMovementSimulator(config);
        AmbuTrackSimulatorClient client = new AmbuTrackSimulatorClient(
                config.apiUrl(), new ObjectMapper().findAndRegisterModules(), Clock.systemUTC());

        List<SimulatedAmbulance> initialFleet = movementSimulator.positions();
        List<AmbuTrackSimulatorClient.RegisteredAmbulance> registered =
                client.registerFleet(initialFleet);
        client.postPings(initialFleet, registered);
        AutoAcceptCoordinator autoAcceptCoordinator = config.autoAccept()
                ? new AutoAcceptCoordinator(client)
                : null;
        Random acceptanceRandom = new Random(config.seed() ^ 0x5EED5EEDL);

        while (!Thread.currentThread().isInterrupted()) {
            if (autoAcceptCoordinator != null) {
                client.autoAcceptOffers(
                        registered,
                        config.acceptProbability(),
                        acceptanceRandom,
                        autoAcceptCoordinator);
            }
            Thread.sleep(config.intervalSeconds() * 1000L);
            movementSimulator.tick();
            List<SimulatedAmbulance> positions = autoAcceptCoordinator == null
                    ? movementSimulator.positions()
                    : movementSimulator.driveToward(autoAcceptCoordinator.targets());
            client.postPings(positions, registered);
            if (autoAcceptCoordinator != null) {
                autoAcceptCoordinator.updateArrival(positions);
            }
        }
    }
}
