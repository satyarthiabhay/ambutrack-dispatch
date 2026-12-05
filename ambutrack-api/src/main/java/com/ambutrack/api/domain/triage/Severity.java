package com.ambutrack.api.domain.triage;

public enum Severity {
    LOW,
    MEDIUM,
    CRITICAL;

    public static Severity max(Severity first, Severity second) {
        return first.ordinal() >= second.ordinal() ? first : second;
    }
}
