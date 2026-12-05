package com.ambutrack.api.api.ambulance;

import com.ambutrack.api.domain.AmbulanceStatus;
import java.util.UUID;

public record AmbulanceRegistrationResponse(
        UUID ambulanceId, String callSign, AmbulanceStatus status) {
}
