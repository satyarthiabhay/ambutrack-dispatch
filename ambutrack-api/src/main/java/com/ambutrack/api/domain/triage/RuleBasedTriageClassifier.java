package com.ambutrack.api.domain.triage;

import java.util.Locale;

public class RuleBasedTriageClassifier implements TriageClassifier {
    @Override
    public TriageResult classify(TriageInput input) {
        String notes = input.notes() == null ? "" : input.notes().toLowerCase(Locale.ROOT);
        if (containsAny(notes, "chest pain", "unconscious", "not breathing", "bleeding")) {
            return new TriageResult(
                    Severity.CRITICAL, "Critical symptom keyword detected",
                    "RULES", null, null, null, 0);
        }
        if (containsAny(notes, "fracture", "fever")) {
            return new TriageResult(
                    Severity.MEDIUM, "Moderate symptom keyword detected",
                    "RULES", null, null, null, 0);
        }
        return new TriageResult(
                Severity.LOW, "No escalation keyword detected",
                "RULES", null, null, null, 0);
    }

    private boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
