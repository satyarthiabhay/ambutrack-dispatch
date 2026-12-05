package com.ambutrack.api.config;

import com.ambutrack.api.domain.triage.RuleBasedTriageClassifier;
import com.ambutrack.api.infra.triage.ResilientTriageService;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class TriageConfiguration {
    @Bean
    RuleBasedTriageClassifier ruleBasedTriageClassifier() {
        return new RuleBasedTriageClassifier();
    }

    @Bean
    CircuitBreaker triageCircuitBreaker() {
        return ResilientTriageService.createCircuitBreaker("ambutrack-triage");
    }
}
