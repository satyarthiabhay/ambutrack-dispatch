package com.ambutrack.api.domain.dispatch;

import com.ambutrack.api.domain.triage.Capability;
import com.ambutrack.api.domain.triage.Severity;
import java.util.Comparator;
import java.util.List;

public final class DispatchRanker {
    private static final int ALS_PENALTY_SECONDS = 120;
    private final double roadFactor;
    private final double averageSpeedKmh;

    public DispatchRanker() {
        this(1.3, 40.0);
    }

    public DispatchRanker(double roadFactor, double averageSpeedKmh) {
        if (roadFactor < 1 || averageSpeedKmh <= 0) {
            throw new IllegalArgumentException("Invalid ETA configuration");
        }
        this.roadFactor = roadFactor;
        this.averageSpeedKmh = averageSpeedKmh;
    }

    public List<DispatchCandidate> rank(
            double pickupLat,
            double pickupLon,
            Severity severity,
            Capability requiredCapability,
            List<DispatchCandidate> candidates) {
        return candidates.stream()
                .filter(candidate -> supports(candidate.capability(), requiredCapability))
                .sorted(Comparator
                        .comparingDouble((DispatchCandidate candidate) ->
                                etaSeconds(
                                        pickupLat,
                                        pickupLon,
                                        severity,
                                        requiredCapability,
                                        candidate))
                        .thenComparing(candidate -> candidate.ambulanceId().toString()))
                .toList();
    }

    public double etaSeconds(
            double pickupLat,
            double pickupLon,
            Severity severity,
            Capability requiredCapability,
            DispatchCandidate candidate) {
        double distanceKm = haversineKm(
                pickupLat, pickupLon, candidate.lat(), candidate.lon());
        double eta = distanceKm * roadFactor / averageSpeedKmh * 3600.0;
        if (severity != Severity.CRITICAL
                && requiredCapability == Capability.BLS
                && candidate.capability() == Capability.ALS) {
            eta += ALS_PENALTY_SECONDS;
        }
        return eta;
    }

    private boolean supports(Capability available, Capability required) {
        return available == Capability.ALS || available == required;
    }

    private static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double latitudeDelta = Math.toRadians(lat2 - lat1);
        double longitudeDelta = Math.toRadians(lon2 - lon1);
        double a = Math.sin(latitudeDelta / 2) * Math.sin(latitudeDelta / 2)
                + Math.cos(Math.toRadians(lat1))
                        * Math.cos(Math.toRadians(lat2))
                        * Math.sin(longitudeDelta / 2)
                        * Math.sin(longitudeDelta / 2);
        return 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }
}
