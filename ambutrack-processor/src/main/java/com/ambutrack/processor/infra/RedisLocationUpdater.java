package com.ambutrack.processor.infra;

import com.ambutrack.common.LocationPing;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoLocation;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class RedisLocationUpdater {
    private static final double ANOMALOUS_SPEED_KMH = 250.0;
    private static final String GEO_KEY = "amb:geo";

    private final StringRedisTemplate redisTemplate;

    public RedisLocationUpdater(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public UpdateResult update(LocationPing ping) {
        String latestKey = "amb:latest:" + ping.ambulanceId();
        Map<Object, Object> current = redisTemplate.opsForHash().entries(latestKey);
        if (!current.isEmpty()) {
            Instant latestTimestamp = Instant.parse((String) current.get("ts"));
            if (!ping.timestamp().isAfter(latestTimestamp)) {
                return UpdateResult.OUT_OF_ORDER;
            }
            double elapsedSeconds = secondsBetween(latestTimestamp, ping.timestamp());
            double speedKmh = haversineKm(
                    Double.parseDouble((String) current.get("lat")),
                    Double.parseDouble((String) current.get("lon")),
                    ping.lat(),
                    ping.lon()) / (elapsedSeconds / 3600.0);
            if (speedKmh > ANOMALOUS_SPEED_KMH) {
                return UpdateResult.ANOMALOUS;
            }
        }

        redisTemplate.opsForHash().putAll(latestKey, Map.of(
                "lat", Double.toString(ping.lat()),
                "lon", Double.toString(ping.lon()),
                "speed", Double.toString(ping.speedKmh()),
                "heading", Double.toString(ping.heading()),
                "ts", ping.timestamp().toString()));
        redisTemplate.opsForGeo().add(
                GEO_KEY,
                new GeoLocation<>(
                        ping.ambulanceId().toString(), new Point(ping.lon(), ping.lat())));
        return UpdateResult.UPDATED;
    }

    private double secondsBetween(Instant earlier, Instant later) {
        Duration duration = Duration.between(earlier, later);
        return duration.getSeconds() + duration.getNano() / 1_000_000_000.0;
    }

    static double haversineKm(double lat1, double lon1, double lat2, double lon2) {
        double latitudeDelta = Math.toRadians(lat2 - lat1);
        double longitudeDelta = Math.toRadians(lon2 - lon1);
        double a = Math.sin(latitudeDelta / 2) * Math.sin(latitudeDelta / 2)
                + Math.cos(Math.toRadians(lat1))
                        * Math.cos(Math.toRadians(lat2))
                        * Math.sin(longitudeDelta / 2)
                        * Math.sin(longitudeDelta / 2);
        return 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    public enum UpdateResult {
        UPDATED,
        ANOMALOUS,
        OUT_OF_ORDER
    }
}
