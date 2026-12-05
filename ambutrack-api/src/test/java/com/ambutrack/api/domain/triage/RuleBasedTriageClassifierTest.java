package com.ambutrack.api.domain.triage;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RuleBasedTriageClassifierTest {
    private final RuleBasedTriageClassifier classifier = new RuleBasedTriageClassifier();

    @Test
    void assignsCriticalForEmergencyKeywords() {
        assertThat(classifier.classify(new TriageInput("patient is unconscious", 1)).severity())
                .isEqualTo(Severity.CRITICAL);
        assertThat(classifier.classify(new TriageInput("severe chest pain", 1)).severity())
                .isEqualTo(Severity.CRITICAL);
    }

    @Test
    void assignsMediumForModerateKeywordsAndLowByDefault() {
        assertThat(classifier.classify(new TriageInput("possible fracture", 1)).severity())
                .isEqualTo(Severity.MEDIUM);
        assertThat(classifier.classify(new TriageInput("needs assistance", 1)).severity())
                .isEqualTo(Severity.LOW);
    }
}
