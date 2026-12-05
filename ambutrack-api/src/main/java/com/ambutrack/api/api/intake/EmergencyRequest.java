package com.ambutrack.api.api.intake;

import com.ambutrack.api.domain.triage.Capability;
import com.ambutrack.api.domain.triage.Severity;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record EmergencyRequest(
        @NotNull @DecimalMin("-90.0") @DecimalMax("90.0") Double lat,
        @NotNull @DecimalMin("-180.0") @DecimalMax("180.0") Double lon,
        Severity severity,
        @NotNull @Min(1) @Max(50) Integer patientCount,
        @NotNull Capability requiredCapability,
        @Size(max = 500) String notes) {
}
