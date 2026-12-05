package com.ambutrack.api.domain.dispatch;

import static org.assertj.core.api.Assertions.assertThat;

import com.ambutrack.api.domain.triage.Capability;
import com.ambutrack.api.domain.triage.Severity;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DispatchRankerTest {
    private final DispatchRanker ranker = new DispatchRanker();

    @Test
    void ranksByEtaAndPenalizesAlsForNonCriticalBlsRequests() {
        UUID blsId = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID alsId = UUID.fromString("00000000-0000-0000-0000-000000000002");
        List<DispatchCandidate> candidates = List.of(
                new DispatchCandidate(blsId, Capability.BLS, 12.9716, 77.5946),
                new DispatchCandidate(alsId, Capability.ALS, 12.9740, 77.5946));

        List<DispatchCandidate> ranked = ranker.rank(
                12.9716, 77.5946, Severity.MEDIUM, Capability.BLS, candidates);

        assertThat(ranked).extracting(DispatchCandidate::ambulanceId)
                .containsExactly(blsId, alsId);
    }

    @Test
    void criticalRequestsRankByEtaWithoutAlsPenalty() {
        UUID fartherBlsId = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID nearerAlsId = UUID.fromString("00000000-0000-0000-0000-000000000002");
        List<DispatchCandidate> candidates = List.of(
                new DispatchCandidate(fartherBlsId, Capability.BLS, 12.9816, 77.5946),
                new DispatchCandidate(nearerAlsId, Capability.ALS, 12.9720, 77.5946));

        List<DispatchCandidate> ranked = ranker.rank(
                12.9716, 77.5946, Severity.CRITICAL, Capability.BLS, candidates);

        assertThat(ranked).extracting(DispatchCandidate::ambulanceId)
                .containsExactly(nearerAlsId, fartherBlsId);
    }

    @Test
    void breaksEqualEtaTiesByAmbulanceId() {
        UUID firstId = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID secondId = UUID.fromString("00000000-0000-0000-0000-000000000002");

        List<DispatchCandidate> ranked = ranker.rank(
                12.9716,
                77.5946,
                Severity.CRITICAL,
                Capability.BLS,
                List.of(
                        new DispatchCandidate(secondId, Capability.BLS, 12.9716, 77.5956),
                        new DispatchCandidate(firstId, Capability.BLS, 12.9716, 77.5956)));

        assertThat(ranked).extracting(DispatchCandidate::ambulanceId)
                .containsExactly(firstId, secondId);
    }
}
