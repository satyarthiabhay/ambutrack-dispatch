package com.ambutrack.api.domain.triage;

public interface TriageClassifier {
    TriageResult classify(TriageInput input);
}
