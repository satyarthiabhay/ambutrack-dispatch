package com.ambutrack.common;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

public final class SeededFleetMovement {
    private static final double CENTER_LAT = 12.9716;
    private static final double CENTER_LON = 77.5946;
    private static final double GRID_STEP_DEGREES = 0.0005;

    private final Random random;
    private final List<MutablePosition> fleet;
    private final double latitudeRadius;
    private final double longitudeRadius;
    private final double noise;
    private final double jumpRate;

    public SeededFleetMovement(
            int ambulanceCount, double citySizeKm, long seed, double noise, double jumpRate) {
        this.random = new Random(seed);
        this.fleet = new ArrayList<>(ambulanceCount);
        this.latitudeRadius = citySizeKm / 2.0 / 111.0;
        this.longitudeRadius =
                citySizeKm / 2.0 / (111.0 * Math.cos(Math.toRadians(CENTER_LAT)));
        this.noise = noise;
        this.jumpRate = jumpRate;
        for (int index = 0; index < ambulanceCount; index++) {
            double lat = CENTER_LAT + random.nextDouble(-latitudeRadius, latitudeRadius);
            double lon = CENTER_LON + random.nextDouble(-longitudeRadius, longitudeRadius);
            fleet.add(new MutablePosition(String.format("AMB-%04d", index + 1), lat, lon));
        }
    }

    public List<Position> positions() {
        return fleet.stream().map(MutablePosition::snapshot).toList();
    }

    public void setPosition(String callSign, double lat, double lon) {
        fleet.stream()
                .filter(position -> position.callSign.equals(callSign))
                .findFirst()
                .ifPresent(position -> {
                    position.lat = lat;
                    position.lon = lon;
                });
    }

    public List<Position> tick() {
        for (MutablePosition position : fleet) {
            move(position);
        }
        return positions();
    }

    public List<Position> driveToward(Map<String, Target> targets) {
        for (MutablePosition position : fleet) {
            Target target = targets.get(position.callSign);
            if (target != null) {
                driveToward(position, target);
            }
        }
        return positions();
    }

    private void driveToward(MutablePosition position, Target target) {
        double latDelta = target.lat() - position.lat;
        double lonDelta = target.lon() - position.lon;
        if (Math.hypot(latDelta, lonDelta) <= GRID_STEP_DEGREES) {
            position.lat = target.lat();
            position.lon = target.lon();
        } else {
            position.lat += Math.signum(latDelta) * GRID_STEP_DEGREES;
            position.lon += Math.signum(lonDelta) * GRID_STEP_DEGREES;
        }
        position.speedKmh = 40;
        position.heading = (Math.toDegrees(Math.atan2(lonDelta, latDelta)) + 360) % 360;
    }

    private void move(MutablePosition position) {
        int latDirection = random.nextInt(-1, 2);
        int lonDirection = random.nextInt(-1, 2);
        double lat = position.lat + latDirection * GRID_STEP_DEGREES;
        double lon = position.lon + lonDirection * GRID_STEP_DEGREES;

        if (random.nextDouble() < noise) {
            lat += random.nextDouble(-0.0001, 0.0001);
            lon += random.nextDouble(-0.0001, 0.0001);
        }
        boolean jump = random.nextDouble() < jumpRate;
        if (jump) {
            lat += random.nextBoolean() ? 0.45 : -0.45;
            lon += random.nextBoolean() ? 0.45 : -0.45;
        }

        position.lat = jump
                ? lat
                : clamp(lat, CENTER_LAT - latitudeRadius, CENTER_LAT + latitudeRadius);
        position.lon = jump
                ? lon
                : clamp(lon, CENTER_LON - longitudeRadius, CENTER_LON + longitudeRadius);
        position.speedKmh = random.nextDouble(0, 80);
        position.heading = random.nextDouble(0, 360);
    }

    private double clamp(double value, double minimum, double maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    public record Position(
            String callSign, double lat, double lon, double speedKmh, double heading) {
    }

    public record Target(double lat, double lon) {
    }

    private static final class MutablePosition {
        private final String callSign;
        private double lat;
        private double lon;
        private double speedKmh;
        private double heading;

        private MutablePosition(String callSign, double lat, double lon) {
            this.callSign = callSign;
            this.lat = lat;
            this.lon = lon;
        }

        private Position snapshot() {
            return new Position(callSign, lat, lon, speedKmh, heading);
        }
    }
}
