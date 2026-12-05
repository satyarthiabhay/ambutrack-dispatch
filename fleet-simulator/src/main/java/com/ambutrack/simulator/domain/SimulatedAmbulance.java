package com.ambutrack.simulator.domain;

public record SimulatedAmbulance(
        String callSign, double lat, double lon, double speedKmh, double heading) {
}
