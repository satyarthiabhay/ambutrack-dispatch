package com.ambutrack.api.domain.triage;

public record TriageResult(
        Severity severity,
        String reason,
        String source,
        String model,
        Double confidence,
        String fallbackReason,
        int latencyMs) {
    public TriageResult(Severity severity, String reason) {
        this(severity, reason, "RULES", null, null, null, 0);
    }
}
