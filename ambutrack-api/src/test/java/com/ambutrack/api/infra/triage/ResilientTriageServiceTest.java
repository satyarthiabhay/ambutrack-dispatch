package com.ambutrack.api.infra.triage;

import com.ambutrack.api.domain.triage.RuleBasedTriageClassifier;
import com.ambutrack.api.domain.triage.Severity;
import com.ambutrack.api.domain.triage.TriageInput;
import com.ambutrack.api.domain.triage.TriageResult;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;

class ResilientTriageServiceTest {
    @RegisterExtension
    static final WireMockExtension WIRE_MOCK = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    private final RuleBasedTriageClassifier rules = new RuleBasedTriageClassifier();

    @Test
    void fallsBackToRulesOnProviderFailure() {
        WIRE_MOCK.stubFor(post(urlEqualTo("/chat/completions"))
                .willReturn(aResponse().withStatus(500)));

        TriageResult result = service(Duration.ofMillis(500), newCircuitBreaker())
                .classify(new TriageInput("chest pain", 1));

        assertThat(result.severity()).isEqualTo(Severity.CRITICAL);
        assertThat(result.source()).isEqualTo("RULES");
        assertThat(result.fallbackReason()).isEqualTo("provider_error");
    }

    @Test
    void fallsBackToRulesOnTimeout() {
        WIRE_MOCK.stubFor(post(urlEqualTo("/chat/completions"))
                .willReturn(aResponse().withFixedDelay(300)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"choices\":[]}")));

        TriageResult result = service(Duration.ofMillis(75), newCircuitBreaker())
                .classify(new TriageInput("chest pain", 1));

        assertThat(result.severity()).isEqualTo(Severity.CRITICAL);
        assertThat(result.source()).isEqualTo("RULES");
        assertThat(result.fallbackReason()).isEqualTo("timeout");
    }

    @Test
    void fallsBackWhenCircuitIsOpen() {
        WIRE_MOCK.stubFor(post(urlEqualTo("/chat/completions"))
                .willReturn(aResponse().withStatus(500)));
        ResilientTriageService service = service(Duration.ofMillis(500), newCircuitBreaker());

        for (int i = 0; i < 10; i++) {
            service.classify(new TriageInput("chest pain", 1));
        }
        TriageResult result = service.classify(new TriageInput("chest pain", 1));

        assertThat(result.fallbackReason()).isEqualTo("circuit_open");
        WIRE_MOCK.verify(10, postRequestedFor(urlEqualTo("/chat/completions")));
    }

    @Test
    void rulesProviderWorksWithoutCallingAi() {
        TriageResult result = new ResilientTriageService(
                        null,
                        rules,
                        newCircuitBreaker(),
                        new SimpleMeterRegistry(),
                        "rules")
                .classify(new TriageInput("fracture", 1));

        assertThat(result.severity()).isEqualTo(Severity.MEDIUM);
        assertThat(result.source()).isEqualTo("RULES");
        assertThat(result.fallbackReason()).isNull();
    }

    private ResilientTriageService service(Duration timeout, CircuitBreaker circuitBreaker) {
        GroqTriageClassifier groq = new GroqTriageClassifier(
                "http://localhost:" + WIRE_MOCK.getPort() + "/chat/completions",
                "wiremock-test-key",
                "triage-test-model",
                timeout,
                new ObjectMapper());
        return new ResilientTriageService(
                groq, rules, circuitBreaker, new SimpleMeterRegistry(), "groq");
    }

    private CircuitBreaker newCircuitBreaker() {
        return ResilientTriageService.createCircuitBreaker("test-triage");
    }
}
