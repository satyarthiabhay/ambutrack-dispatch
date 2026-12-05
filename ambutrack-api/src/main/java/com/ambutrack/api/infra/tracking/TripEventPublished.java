package com.ambutrack.api.infra.tracking;

import java.util.Map;
import java.util.UUID;

public record TripEventPublished(UUID tripId, String type, Map<String, ?> detail) {
}
