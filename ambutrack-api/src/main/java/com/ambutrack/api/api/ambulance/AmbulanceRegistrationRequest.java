package com.ambutrack.api.api.ambulance;

import com.ambutrack.api.domain.triage.Capability;
import jakarta.validation.constraints.NotNull;

public record AmbulanceRegistrationRequest(@NotNull Capability capability) {
}
