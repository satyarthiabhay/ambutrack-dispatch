package com.ambutrack.api.domain.triage;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import org.junit.jupiter.api.Test;

class TriageEvaluationTest {
    @Test
    void evaluatesRuleClassifierAgainstSyntheticNotes() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        try (InputStream stream = getClass().getResourceAsStream("/triage-eval.json")) {
            assertThat(stream).isNotNull();
            JsonNode cases = mapper.readTree(stream);
            assertThat(cases.size()).isBetween(40, 50);

            RuleBasedTriageClassifier classifier = new RuleBasedTriageClassifier();
            long correct = 0;
            for (JsonNode sample : cases) {
                Severity expected = Severity.valueOf(sample.path("label").asText());
                Severity actual = classifier.classify(new TriageInput(
                        sample.path("notes").asText(),
                        sample.path("patientCount").asInt())).severity();
                if (actual == expected) {
                    correct++;
                }
            }
            double agreement = correct * 100.0 / cases.size();
            System.out.printf("Rule triage eval agreement: %.1f%% (%d/%d)%n",
                    agreement, correct, cases.size());
            assertThat(correct).isGreaterThan(0);
        }
    }
}
