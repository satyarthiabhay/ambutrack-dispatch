package com.ambutrack.api.api.intake;

import com.ambutrack.api.domain.triage.Severity;
import java.util.UUID;

public record EmergencyResponse(
        UUID tripId,
        String status,
        String trackingToken,
        Severity severity,
        String triageSource,
        UUID assignedAmbulanceId,
        Integer etaSeconds) {
}
