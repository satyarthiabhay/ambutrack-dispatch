package com.ambutrack.simulator.config;

public record FleetSimulatorConfig(
        int ambulances,
        int intervalSeconds,
        double citySizeKm,
        long seed,
        double noise,
        double jumpRate,
        String apiUrl,
        boolean autoAccept,
        double acceptProbability) {

    public FleetSimulatorConfig {
        if (ambulances < 1) {
            throw new IllegalArgumentException("--ambulances must be at least 1");
        }
        if (intervalSeconds < 1) {
            throw new IllegalArgumentException("--interval must be at least 1 second");
        }
        if (citySizeKm <= 0) {
            throw new IllegalArgumentException("--city-size must be positive");
        }
        if (noise < 0 || noise > 1) {
            throw new IllegalArgumentException("--noise must be between 0 and 1");
        }
        if (jumpRate < 0 || jumpRate > 1) {
            throw new IllegalArgumentException("--jump-rate must be between 0 and 1");
        }
        if (acceptProbability < 0 || acceptProbability > 1) {
            throw new IllegalArgumentException("--accept-probability must be between 0 and 1");
        }
        if (apiUrl == null || apiUrl.isBlank()) {
            throw new IllegalArgumentException("--api-url must not be blank");
        }
    }

    public FleetSimulatorConfig(
            int ambulances,
            int intervalSeconds,
            double citySizeKm,
            long seed,
            double noise,
            double jumpRate,
            String apiUrl) {
        this(ambulances, intervalSeconds, citySizeKm, seed, noise, jumpRate, apiUrl, false, 1.0);
    }

    public static FleetSimulatorConfig parse(String[] args) {
        int ambulances = 200;
        int interval = 3;
        double citySize = 20;
        long seed = 42;
        double noise = 0.01;
        double jumpRate = 0.001;
        String apiUrl = "http://localhost:8080";
        boolean autoAccept = false;
        double acceptProbability = 1.0;

        for (int i = 0; i < args.length; i++) {
            String name = args[i];
            if (name.equals("--auto-accept")) {
                autoAccept = true;
                continue;
            }
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("Missing value for " + name);
            }
            String value = args[++i];
            try {
                switch (name) {
                    case "--ambulances" -> ambulances = Integer.parseInt(value);
                    case "--interval" -> interval = Integer.parseInt(value);
                    case "--city-size" -> citySize = Double.parseDouble(value);
                    case "--seed" -> seed = Long.parseLong(value);
                    case "--noise" -> noise = Double.parseDouble(value);
                    case "--jump-rate" -> jumpRate = Double.parseDouble(value);
                    case "--api-url" -> apiUrl = value;
                    case "--accept-probability" -> acceptProbability = Double.parseDouble(value);
                    default -> throw new IllegalArgumentException("Unknown option: " + name);
                }
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException("Invalid value for " + name, exception);
            }
        }

        return new FleetSimulatorConfig(
                ambulances,
                interval,
                citySize,
                seed,
                noise,
                jumpRate,
                apiUrl,
                autoAccept,
                acceptProbability);
    }
}
