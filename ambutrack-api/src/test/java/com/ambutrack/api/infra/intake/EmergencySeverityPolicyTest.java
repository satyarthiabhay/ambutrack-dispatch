package com.ambutrack.api.infra.intake;

import static org.assertj.core.api.Assertions.assertThat;

import com.ambutrack.api.domain.triage.Severity;
import org.junit.jupiter.api.Test;

class EmergencySeverityPolicyTest {
    @Test
    void callerCriticalSeverityCannotBeDowngradedByLowAiResult() {
        assertThat(EmergencyIntakeService.resolveSeverity(
                Severity.CRITICAL, Severity.LOW))
                .isEqualTo(Severity.CRITICAL);
    }

    @Test
    void triageDecidesSeverityWhenCallerOmitsIt() {
        assertThat(EmergencyIntakeService.resolveSeverity(null, Severity.MEDIUM))
                .isEqualTo(Severity.MEDIUM);
    }
}
