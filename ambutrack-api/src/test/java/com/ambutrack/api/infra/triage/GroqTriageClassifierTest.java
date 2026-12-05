package com.ambutrack.api.infra.triage;

import com.ambutrack.api.domain.triage.Severity;
import com.ambutrack.api.domain.triage.TriageInput;
import com.ambutrack.api.domain.triage.TriageResult;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;

class GroqTriageClassifierTest {
    @RegisterExtension
    static final WireMockExtension WIRE_MOCK = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    @Test
    void sendsOnlyNotesAndPatientCountAndParsesStrictJsonResponse() {
        WIRE_MOCK.stubFor(post(urlEqualTo("/chat/completions"))
                .withRequestBody(equalToJson("""
                        {
                          "model": "triage-test-model",
                          "temperature": 0,
                          "response_format": {"type": "json_object"},
                          "messages": [
                            {"role":"system","content": "Classify emergency severity. Return JSON only with exactly severity, confidence, and reason. severity must be LOW, MEDIUM, or CRITICAL; confidence must be 0..1. Use only notes and patientCount."},
                            {"role":"user","content": "{\\"notes\\":\\"chest pain\\",\\"patientCount\\":2}"}
                          ]
                        }
                        """, true, true))
                .willReturn(aResponse()
                        .withHeader("Content-Type", "application/json")
                        .withBody(completionResponse(
                                "{\"severity\":\"CRITICAL\",\"confidence\":0.91,"
                                        + "\"reason\":\"Chest pain reported\"}"))));

        GroqTriageClassifier classifier = classifier(Duration.ofMillis(500));

        TriageResult result = classifier.classify(new TriageInput("chest pain", 2));

        assertThat(result.severity()).isEqualTo(Severity.CRITICAL);
        assertThat(result.source()).isEqualTo("AI");
        assertThat(result.model()).isEqualTo("triage-test-model");
        assertThat(result.confidence()).isEqualTo(0.91);
        WIRE_MOCK.verify(1, postRequestedFor(urlEqualTo("/chat/completions")));
    }

    @Test
    void rejectsMalformedAiJson() {
        WIRE_MOCK.stubFor(post(urlEqualTo("/chat/completions"))
                .willReturn(aResponse()
                        .withHeader("Content-Type", "application/json")
                        .withBody(completionResponse("{not-json"))));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> classifier(Duration.ofMillis(500))
                                .classify(new TriageInput("symptoms", 1)))
                .isInstanceOf(TriageProviderException.class)
                .extracting("reason")
                .isEqualTo("invalid_response");
    }

    @Test
    void rejectsUnknownSeverityAndOutOfRangeConfidence() {
        for (String content : new String[] {
            "{\"severity\":\"URGENT\",\"confidence\":0.5,\"reason\":\"unknown severity\"}",
            "{\"severity\":\"LOW\",\"confidence\":1.2,\"reason\":\"invalid confidence\"}"
        }) {
            WIRE_MOCK.stubFor(post(urlEqualTo("/chat/completions"))
                    .willReturn(aResponse()
                            .withHeader("Content-Type", "application/json")
                            .withBody(completionResponse(content))));
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> classifier(Duration.ofMillis(500))
                                    .classify(new TriageInput("symptoms", 1)))
                    .isInstanceOf(TriageProviderException.class)
                    .extracting("reason")
                    .isEqualTo("invalid_response");
        }
    }

    private GroqTriageClassifier classifier(Duration timeout) {
        return new GroqTriageClassifier(
                "http://localhost:" + WIRE_MOCK.getPort() + "/chat/completions",
                "wiremock-test-key",
                "triage-test-model",
                timeout,
                new ObjectMapper());
    }

    private static String completionResponse(String content) {
        try {
            return new ObjectMapper().writeValueAsString(java.util.Map.of(
                    "choices",
                    java.util.List.of(java.util.Map.of(
                            "message", java.util.Map.of("content", content)))));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
