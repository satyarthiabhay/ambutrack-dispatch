package com.ambutrack.api.infra.tracking;

import com.ambutrack.api.infra.intake.EmergencyIntakeService;
import com.ambutrack.common.LocationPing;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Component
public class SseBroadcaster {
    private static final Logger LOGGER = LoggerFactory.getLogger(SseBroadcaster.class);

    private final EmergencyIntakeService intakeService;
    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;
    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<Subscriber>> subscribers =
            new ConcurrentHashMap<>();

    public SseBroadcaster(
            EmergencyIntakeService intakeService,
            JdbcTemplate jdbcTemplate,
            StringRedisTemplate redisTemplate,
            MeterRegistry meterRegistry) {
        this.intakeService = intakeService;
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
        Gauge.builder("sse_clients", this, SseBroadcaster::clientCount)
                .register(meterRegistry);
    }

    public SseEmitter open(UUID tripId, String token) {
        intakeService.requireValidTrackingToken(tripId, token);
        Subscriber subscriber = new Subscriber(tripId, new SseEmitter(0L));
        subscribers.computeIfAbsent(tripId, ignored -> new CopyOnWriteArrayList<>())
                .add(subscriber);
        subscriber.emitter().onCompletion(() -> remove(subscriber));
        subscriber.emitter().onTimeout(() -> {
            remove(subscriber);
            subscriber.emitter().complete();
        });
        subscriber.emitter().onError(error -> remove(subscriber));

        try {
            TripState current = findCurrentState(tripId);
            Map<String, Object> status = new HashMap<>();
            status.put("tripId", tripId);
            status.put("status", current.status());
            status.put("ambulanceId", current.ambulanceId());
            status.put("callSign", current.callSign());
            List<PendingEvent> initialEvents = new ArrayList<>();
            initialEvents.add(new PendingEvent("status", status));
            if (current.ambulanceId() != null) {
                Map<Object, Object> position = redisTemplate.opsForHash()
                        .entries("amb:latest:" + current.ambulanceId());
                if (!position.isEmpty()) {
                    initialEvents.add(new PendingEvent(
                            "location",
                            Map.of(
                                    "tripId", tripId,
                                    "ambulanceId", current.ambulanceId(),
                                    "callSign", current.callSign(),
                                    "lat", position.get("lat"),
                                    "lon", position.get("lon"),
                                    "ts", position.get("ts"))));
                }
            }
            subscriber.initialize(initialEvents);
        } catch (RuntimeException exception) {
            remove(subscriber);
            subscriber.emitter().completeWithError(exception);
            throw exception;
        }
        return subscriber.emitter();
    }

    @KafkaListener(
            topics = "ambulance.locations",
            groupId = "sse-broadcaster",
            containerFactory = "sseKafkaListenerContainerFactory",
            autoStartup = "${ambutrack.sse.kafka-listener-enabled:true}")
    public void onLocationPing(LocationPing ping) {
        List<TripLocation> trips = jdbcTemplate.query(
                """
                SELECT t.id, a.call_sign FROM trip t
                JOIN ambulance a ON a.id = t.ambulance_id
                WHERE t.ambulance_id = ? AND t.status NOT IN ('COMPLETED', 'CANCELLED')
                """,
                (result, row) -> new TripLocation(
                        result.getObject("id", UUID.class),
                        result.getString("call_sign")),
                ping.ambulanceId());
        Map<String, Object> event = Map.of(
                "ambulanceId", ping.ambulanceId(),
                "callSign", trips.isEmpty() ? "" : trips.get(0).callSign(),
                "lat", ping.lat(),
                "lon", ping.lon(),
                "speedKmh", ping.speedKmh(),
                "heading", ping.heading(),
                "ts", ping.timestamp());
        for (TripLocation trip : trips) {
            publish(trip.tripId(), new PendingEvent("location", event));
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onTripEvent(TripEventPublished event) {
        if ("STATUS_CHANGED".equals(event.type())) {
            TripState current = findCurrentState(event.tripId());
            Map<String, Object> status = new HashMap<>();
            status.put("tripId", event.tripId());
            status.put("status", event.detail().get("to"));
            status.put("ambulanceId", current.ambulanceId());
            status.put("callSign", current.callSign());
            publish(event.tripId(), new PendingEvent("status", status));
        } else if ("ETA_UPDATED".equals(event.type())) {
            publish(event.tripId(), new PendingEvent("eta", event.detail()));
        }
    }

    @Scheduled(fixedRate = 15000)
    public void sendKeepAlives() {
        for (CopyOnWriteArrayList<Subscriber> tripSubscribers : subscribers.values()) {
            for (Subscriber subscriber : tripSubscribers) {
                subscriber.sendKeepAlive();
            }
        }
    }

    private TripState findCurrentState(UUID tripId) {
        List<TripState> states = jdbcTemplate.query(
                """
                SELECT t.status, t.ambulance_id, a.call_sign
                FROM trip t LEFT JOIN ambulance a ON a.id = t.ambulance_id
                WHERE t.id = ?
                """,
                (result, row) -> new TripState(
                        result.getString("status"),
                        result.getObject("ambulance_id", UUID.class),
                        result.getString("call_sign")),
                tripId);
        if (states.isEmpty()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "Trip not found");
        }
        return states.get(0);
    }

    private void publish(UUID tripId, PendingEvent event) {
        List<Subscriber> tripSubscribers = subscribers.get(tripId);
        if (tripSubscribers == null) {
            return;
        }
        for (Subscriber subscriber : tripSubscribers) {
            subscriber.send(event);
        }
    }

    private void remove(Subscriber subscriber) {
        CopyOnWriteArrayList<Subscriber> tripSubscribers = subscribers.get(subscriber.tripId());
        if (tripSubscribers != null) {
            tripSubscribers.remove(subscriber);
            if (tripSubscribers.isEmpty()) {
                subscribers.remove(subscriber.tripId(), tripSubscribers);
            }
        }
    }

    private double clientCount() {
        return subscribers.values().stream().mapToInt(List::size).sum();
    }

    private record TripState(String status, UUID ambulanceId, String callSign) {
    }

    private record TripLocation(UUID tripId, String callSign) {
    }

    private record PendingEvent(String name, Object data) {
    }

    private static final class Subscriber {
        private final UUID tripId;
        private final SseEmitter emitter;
        private final List<PendingEvent> queued = new ArrayList<>();
        private boolean initialized;

        Subscriber(UUID tripId, SseEmitter emitter) {
            this.tripId = tripId;
            this.emitter = emitter;
        }

        UUID tripId() {
            return tripId;
        }

        SseEmitter emitter() {
            return emitter;
        }

        synchronized void initialize(List<PendingEvent> initialEvents) {
            for (PendingEvent event : initialEvents) {
                write(event);
            }
            initialized = true;
            for (PendingEvent event : queued) {
                write(event);
            }
            queued.clear();
        }

        synchronized void send(PendingEvent event) {
            if (!initialized) {
                queued.add(event);
                return;
            }
            write(event);
        }

        synchronized void sendKeepAlive() {
            if (initialized) {
                try {
                    emitter.send(SseEmitter.event().comment("keep-alive"));
                } catch (IOException exception) {
                    LOGGER.debug("SSE client disconnected for trip {}", tripId, exception);
                    emitter.completeWithError(exception);
                }
            }
        }

        private void write(PendingEvent event) {
            try {
                emitter.send(SseEmitter.event().name(event.name()).data(event.data()));
            } catch (IOException exception) {
                LOGGER.debug("SSE client disconnected for trip {}", tripId, exception);
                emitter.completeWithError(exception);
            }
        }
    }
}
