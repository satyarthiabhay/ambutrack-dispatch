package com.ambutrack.api.infra.ambulance;

public final class PingBrokerUnavailableException extends RuntimeException {
    public PingBrokerUnavailableException(Throwable cause) {
        super("Location event broker is unavailable", cause);
    }
}
