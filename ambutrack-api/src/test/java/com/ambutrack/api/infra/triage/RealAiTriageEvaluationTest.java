package com.ambutrack.api.infra.triage;

import com.ambutrack.api.domain.triage.Severity;
import com.ambutrack.api.domain.triage.TriageInput;
import com.ambutrack.api.domain.triage.TriageResult;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.InputStream;
import java.time.Duration;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

@EnabledIfSystemProperty(named = "ambutrack.triage.eval", matches = "true")
class RealAiTriageEvaluationTest {
    @Test
    void printsRealProviderAgreement() throws Exception {
        String apiKey = System.getenv("GROQ_API_KEY");
        String model = System.getenv("GROQ_MODEL");
        Assumptions.assumeTrue(apiKey != null && !apiKey.isBlank(),
                "Set GROQ_API_KEY to run the real AI evaluation");
        Assumptions.assumeTrue(model != null && !model.isBlank(),
                "Set GROQ_MODEL to run the real AI evaluation");

        String endpoint = System.getenv().getOrDefault(
                "GROQ_CHAT_COMPLETIONS_URL",
                "https://api.groq.com/openai/v1/chat/completions");
        GroqTriageClassifier classifier = new GroqTriageClassifier(
                endpoint,
                apiKey,
                model,
                Duration.ofMillis(1500),
                new ObjectMapper());
        ObjectMapper mapper = new ObjectMapper();
        try (InputStream stream = getClass().getResourceAsStream("/triage-eval.json")) {
            JsonNode cases = mapper.readTree(stream);
            int correct = 0;
            for (JsonNode sample : cases) {
                TriageResult result = classifier.classify(new TriageInput(
                        sample.path("notes").asText(),
                        sample.path("patientCount").asInt()));
                if (result.severity() == Severity.valueOf(sample.path("label").asText())) {
                    correct++;
                }
            }
            double agreement = correct * 100.0 / cases.size();
            System.out.printf("Real AI triage eval agreement: %.1f%% (%d/%d)%n",
                    agreement, correct, cases.size());
            assertThat(cases.size()).isBetween(40, 50);
        }
    }
}
