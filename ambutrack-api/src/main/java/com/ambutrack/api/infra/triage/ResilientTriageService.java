package com.ambutrack.api.infra.triage;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

import com.ambutrack.api.domain.triage.RuleBasedTriageClassifier;
import com.ambutrack.api.domain.triage.TriageClassifier;
import com.ambutrack.api.domain.triage.TriageInput;
import com.ambutrack.api.domain.triage.TriageResult;
@Service
@Primary
public class ResilientTriageService implements TriageClassifier {
    private static final Logger LOGGER = LoggerFactory.getLogger(ResilientTriageService.class);

    private final GroqTriageClassifier groqClassifier;
    private final RuleBasedTriageClassifier rulesClassifier;
    private final CircuitBreaker circuitBreaker;
    private final MeterRegistry meterRegistry;
    private final String provider;

    @Autowired
    public ResilientTriageService(
            GroqTriageClassifier groqClassifier,
            RuleBasedTriageClassifier rulesClassifier,
            CircuitBreaker circuitBreaker,
            MeterRegistry meterRegistry,
            @Value("${ambutrack.triage.provider:}") String configuredProvider,
            @Value("${GROQ_API_KEY:}") String apiKey) {
        this.groqClassifier = groqClassifier;
        this.rulesClassifier = rulesClassifier;
        this.circuitBreaker = circuitBreaker;
        this.meterRegistry = meterRegistry;
        this.provider = apiKey == null || apiKey.isBlank()
                ? "rules"
                : configuredProvider == null || configuredProvider.isBlank()
                        ? "groq"
                        : configuredProvider.toLowerCase(Locale.ROOT);
        if (!this.provider.equals("rules") && !this.provider.equals("groq")) {
            throw new IllegalArgumentException(
                    "AMBUTRACK_TRIAGE_PROVIDER must be groq or rules");
        }
    }

    ResilientTriageService(
            GroqTriageClassifier groqClassifier,
            RuleBasedTriageClassifier rulesClassifier,
            CircuitBreaker circuitBreaker,
            MeterRegistry meterRegistry,
            String provider) {
        this(groqClassifier, rulesClassifier, circuitBreaker, meterRegistry, provider, "configured");
    }

    @Override
    public TriageResult classify(TriageInput input) {
        long start = System.nanoTime();
        try {
            if (provider.equals("rules")) {
                return withLatency(rulesClassifier.classify(input), start, null);
            }
            try {
                TriageResult result = circuitBreaker.executeSupplier(
                        () -> groqClassifier.classify(input));
                return withLatency(result, start, null);
            } catch (CallNotPermittedException exception) {
                return fallback(input, "circuit_open", start);
            } catch (TriageProviderException exception) {
                return fallback(input, exception.reason(), start);
            } catch (RuntimeException exception) {
                LOGGER.warn("AI triage failed; using rules fallback: provider_error");
                return fallback(input, "provider_error", start);
            }
        } finally {
            meterRegistry.timer("triage_latency")
                    .record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
        }
    }

    private TriageResult fallback(TriageInput input, String reason, long start) {
        LOGGER.warn("AI triage fallback to rules: {}", reason);
        meterRegistry.counter("triage_fallback_total", "reason", reason).increment();
        return withLatency(rulesClassifier.classify(input), start, reason);
    }

    private TriageResult withLatency(TriageResult result, long start, String fallbackReason) {
        int latencyMs = (int) Math.min(
                Integer.MAX_VALUE,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        return new TriageResult(
                result.severity(),
                result.reason(),
                result.source(),
                result.model(),
                result.confidence(),
                fallbackReason,
                latencyMs);
    }

    public static CircuitBreaker createCircuitBreaker(String name) {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .failureRateThreshold(50)
                .slidingWindowSize(10)
                .minimumNumberOfCalls(10)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .build();
        return CircuitBreaker.of(name, config);
    }
}
