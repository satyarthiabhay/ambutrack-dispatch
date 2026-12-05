package com.ambutrack.api.domain.dispatch;

import com.ambutrack.api.domain.triage.Capability;
import java.util.UUID;

public record DispatchCandidate(
        UUID ambulanceId, Capability capability, double lat, double lon) {
}
