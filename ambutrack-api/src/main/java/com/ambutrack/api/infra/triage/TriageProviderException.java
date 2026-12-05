package com.ambutrack.api.infra.triage;

public final class TriageProviderException extends RuntimeException {
    private final String reason;

    public TriageProviderException(String reason, String message) {
        super(message);
        this.reason = reason;
    }

    public TriageProviderException(String reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public String reason() {
        return reason;
    }
}
