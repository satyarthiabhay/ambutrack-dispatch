package com.ambutrack.api.infra.local;

import com.ambutrack.api.infra.ambulance.KafkaPingPublisher;
import com.ambutrack.api.infra.dispatch.DispatchService;
import com.ambutrack.api.domain.TripStatus;
import com.ambutrack.api.infra.tracking.TripTrackingService;
import com.ambutrack.common.LocationPing;
import com.ambutrack.common.SeededFleetMovement;
import java.time.Clock;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@Profile("local")
public class LocalDemoSimulationService {
    private static final double ARRIVAL_TOLERANCE_KM = 0.08;

    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;
    private final KafkaPingPublisher pingPublisher;
    private final DispatchService dispatchService;
    private final TripTrackingService trackingService;
    private final Clock clock;
    private final boolean enabled;
    private final Set<UUID> offlineAmbulances = new HashSet<>();
    private SeededFleetMovement movement = LocalDemoSeedService.newMovement();

    public LocalDemoSimulationService(
            JdbcTemplate jdbcTemplate,
            StringRedisTemplate redisTemplate,
            KafkaPingPublisher pingPublisher,
            DispatchService dispatchService,
            TripTrackingService trackingService,
            Clock clock,
            @Value("${ambutrack.local.simulation.enabled:true}") boolean enabled) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
        this.pingPublisher = pingPublisher;
        this.dispatchService = dispatchService;
        this.trackingService = trackingService;
        this.clock = clock;
        this.enabled = enabled;
        this.movement.setPosition(
                LocalDemoSeedService.MANUAL_DRIVER_CALL_SIGN,
                LocalDemoSeedService.CENTER_LAT,
                LocalDemoSeedService.CENTER_LON);
    }

    @Scheduled(fixedDelayString = "${ambutrack.local.simulation.interval-ms:2000}")
    public synchronized void tick() {
        if (!enabled) {
            return;
        }
        List<AmbulanceRef> ambulances = jdbcTemplate.query(
                """
                SELECT id, call_sign FROM ambulance
                WHERE call_sign ~ '^AMB-00(0[1-9]|1[0-9]|2[0-5])$'
                ORDER BY call_sign
                """,
                (result, row) -> new AmbulanceRef(
                        result.getObject("id", UUID.class),
                        result.getString("call_sign")));
        if (ambulances.isEmpty()) {
            return;
        }

        Map<String, SeededFleetMovement.Target> targets = new HashMap<>();
        Map<UUID, ActiveTrip> activeTrips = new HashMap<>();
        for (AmbulanceRef ambulance : ambulances) {
            if (ambulance.callSign().equals(LocalDemoSeedService.MANUAL_DRIVER_CALL_SIGN)) {
                continue;
            }
            DispatchService.OfferDetails offer = dispatchService.findMyPendingOffer(ambulance.id());
            if (offer != null) {
                dispatchService.acceptOffer(offer.offerId(), ambulance.id());
                trackingService.changeStatus(
                        offer.tripId(), ambulance.id(), TripStatus.EN_ROUTE_TO_PATIENT);
            }
            List<ActiveTrip> assignedTrips = jdbcTemplate.query(
                    """
                    SELECT id, ST_Y(pickup::geometry) AS lat, ST_X(pickup::geometry) AS lon,
                           status
                    FROM trip
                    WHERE ambulance_id = ?
                      AND status IN ('ASSIGNED', 'EN_ROUTE_TO_PATIENT')
                    """,
                    (result, row) -> new ActiveTrip(
                            result.getObject("id", UUID.class),
                            result.getDouble("lat"),
                            result.getDouble("lon"),
                            TripStatus.valueOf(result.getString("status"))),
                    ambulance.id());
            if (!assignedTrips.isEmpty()) {
                ActiveTrip trip = assignedTrips.get(0);
                targets.put(
                        ambulance.callSign(),
                        new SeededFleetMovement.Target(trip.pickupLat(), trip.pickupLon()));
                activeTrips.put(ambulance.id(), trip);
            }
        }

        List<SeededFleetMovement.Position> positions = movement.tick();
        if (!targets.isEmpty()) {
            positions = movement.driveToward(targets);
        }
        Map<String, SeededFleetMovement.Position> byCallSign = new HashMap<>();
        positions.forEach(position -> byCallSign.put(position.callSign(), position));

        for (AmbulanceRef ambulance : ambulances) {
            if (offlineAmbulances.contains(ambulance.id())) {
                continue;
            }
            SeededFleetMovement.Position position = byCallSign.get(ambulance.callSign());
            if (position == null) {
                continue;
            }
            if (ambulance.callSign().equals(LocalDemoSeedService.MANUAL_DRIVER_CALL_SIGN)
                    && hasActiveTrip(ambulance.id())) {
                continue;
            }
            ActiveTrip activeTrip = activeTrips.get(ambulance.id());
            if (activeTrip != null && isAtPickup(position, activeTrip)) {
                trackingService.changeStatus(
                        activeTrip.tripId(), ambulance.id(), TripStatus.ON_SCENE);
            }
            pingPublisher.publish(new LocationPing(
                    ambulance.id(),
                    position.lat(),
                    position.lon(),
                    position.speedKmh(),
                    position.heading(),
                    clock.instant()));
            updateLatest(ambulance.id(), position);
        }
    }

    public synchronized void goOffline(UUID ambulanceId) {
        offlineAmbulances.add(ambulanceId);
        redisTemplate.opsForGeo().remove("amb:geo", ambulanceId.toString());
    }

    public synchronized void reset() {
        offlineAmbulances.clear();
        movement = LocalDemoSeedService.newMovement();
        movement.setPosition(
                LocalDemoSeedService.MANUAL_DRIVER_CALL_SIGN,
                LocalDemoSeedService.CENTER_LAT,
                LocalDemoSeedService.CENTER_LON);
    }

    private boolean hasActiveTrip(UUID ambulanceId) {
        Integer count = jdbcTemplate.queryForObject(
                """
                SELECT count(*) FROM trip WHERE ambulance_id = ?
                  AND status NOT IN ('COMPLETED', 'CANCELLED')
                """,
                Integer.class,
                ambulanceId);
        return count != null && count > 0;
    }

    private boolean isAtPickup(
            SeededFleetMovement.Position position, ActiveTrip activeTrip) {
        return distanceKm(
                        position.lat(),
                        position.lon(),
                        activeTrip.pickupLat(),
                        activeTrip.pickupLon())
                <= ARRIVAL_TOLERANCE_KM;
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

    private void updateLatest(UUID ambulanceId, SeededFleetMovement.Position position) {
        redisTemplate.opsForHash().putAll(
                "amb:latest:" + ambulanceId,
                Map.of(
                        "lat", Double.toString(position.lat()),
                        "lon", Double.toString(position.lon()),
                        "speed", Double.toString(position.speedKmh()),
                        "heading", Double.toString(position.heading()),
                        "ts", clock.instant().toString()));
    }

    private record AmbulanceRef(UUID id, String callSign) {
    }

    private record ActiveTrip(UUID tripId, double pickupLat, double pickupLon, TripStatus status) {
    }
}
