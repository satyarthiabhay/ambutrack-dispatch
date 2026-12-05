package com.ambutrack.api.infra.dispatch;

import com.ambutrack.api.infra.tracking.TripEventPublished;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.slf4j.MDC;

@Component
public class TripEventWriter {
    private static final Logger LOGGER = LoggerFactory.getLogger(TripEventWriter.class);
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    public TripEventWriter(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
    }

    public void add(UUID tripId, String type, Map<String, ?> detail) {
        try {
            jdbcTemplate.update(
                    "INSERT INTO trip_event (trip_id, type, detail) VALUES (?, ?, ?::jsonb)",
                    tripId,
                    type,
                    objectMapper.writeValueAsString(detail));
            eventPublisher.publishEvent(new TripEventPublished(tripId, type, Map.copyOf(detail)));
            try (MDC.MDCCloseable ignoredTrip = MDC.putCloseable("tripId", tripId.toString())) {
                Object ambulanceId = detail.get("ambulanceId");
                if (ambulanceId != null) {
                    try (MDC.MDCCloseable ignoredAmbulance =
                            MDC.putCloseable("ambulanceId", ambulanceId.toString())) {
                        LOGGER.info("Trip event persisted: {}", type);
                    }
                } else {
                    LOGGER.info("Trip event persisted: {}", type);
                }
            }
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to serialize trip event", exception);
        }
    }
}
