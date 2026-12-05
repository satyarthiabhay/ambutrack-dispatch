package com.ambutrack.simulator.infra;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.ambutrack.simulator.domain.AmbulanceMovementSimulator;
import com.ambutrack.simulator.domain.SimulatedAmbulance;
public final class AutoAcceptCoordinator {
    private static final double ARRIVAL_TOLERANCE_KM = 0.08;

    private final AmbuTrackSimulatorClient client;
    private final Map<String, ActiveTrip> activeTrips = new HashMap<>();

    public AutoAcceptCoordinator(AmbuTrackSimulatorClient client) {
        this.client = client;
    }

    boolean isActive(String callSign) {
        return activeTrips.containsKey(callSign);
    }

    void add(
            String callSign,
            AmbuTrackSimulatorClient.RegisteredAmbulance ambulance,
            UUID tripId,
            AmbulanceMovementSimulator.Pickup pickup) {
        activeTrips.put(callSign, new ActiveTrip(ambulance, tripId, pickup, false));
    }

    public Map<String, AmbulanceMovementSimulator.Pickup> targets() {
        Map<String, AmbulanceMovementSimulator.Pickup> targets = new HashMap<>();
        activeTrips.forEach((callSign, activeTrip) -> {
            if (!activeTrip.arrived()) {
                targets.put(callSign, activeTrip.pickup());
            }
        });
        return Map.copyOf(targets);
    }

    public void updateArrival(List<SimulatedAmbulance> positions)
            throws IOException, InterruptedException {
        Map<String, SimulatedAmbulance> byCallSign = new HashMap<>();
        for (SimulatedAmbulance position : positions) {
            byCallSign.put(position.callSign(), position);
        }
        for (Map.Entry<String, ActiveTrip> entry : activeTrips.entrySet()) {
            ActiveTrip activeTrip = entry.getValue();
            if (activeTrip.arrived()) {
                continue;
            }
            SimulatedAmbulance position = byCallSign.get(entry.getKey());
            if (position != null
                    && distanceKm(
                                    position.lat(),
                                    position.lon(),
                                    activeTrip.pickup().lat(),
                                    activeTrip.pickup().lon())
                            <= ARRIVAL_TOLERANCE_KM) {
                client.updateTripStatus(
                        activeTrip.ambulance(),
                        activeTrip.tripId(),
                        "ON_SCENE");
                entry.setValue(activeTrip.markArrived());
            }
        }
    }

    private double distanceKm(double lat1, double lon1, double lat2, double lon2) {
        double latitudeDelta = Math.toRadians(lat2 - lat1);
        double longitudeDelta = Math.toRadians(lon2 - lon1);
        double a = Math.sin(latitudeDelta / 2) * Math.sin(latitudeDelta / 2)
                + Math.cos(Math.toRadians(lat1))
                        * Math.cos(Math.toRadians(lat2))
                        * Math.sin(longitudeDelta / 2)
                        * Math.sin(longitudeDelta / 2);
        return 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private record ActiveTrip(
            AmbuTrackSimulatorClient.RegisteredAmbulance ambulance,
            UUID tripId,
            AmbulanceMovementSimulator.Pickup pickup,
            boolean arrived) {
        ActiveTrip markArrived() {
            return new ActiveTrip(ambulance, tripId, pickup, true);
        }
    }
}
