package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.orchestration.AgentRunStore;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FashionAgentRunStartupReconcilerTest {

    @Test
    void closesOrphanedActiveRunsWithoutReplayingBusinessWork() {
        RecordingStore store = new RecordingStore();
        new FashionAgentRunStartupReconciler(store).onApplicationReady();

        assertThat(store.reconcileCalls).isEqualTo(1);
        assertThat(store.cutoff).isNotNull();
    }

    private static final class RecordingStore implements AgentRunStore {
        private int reconcileCalls;
        private Instant cutoff;

        @Override public void start(Run run) { }
        @Override public void step(Step step) { }
        @Override public void update(String runId, String userId, String status, String stage) { }
        @Override public Optional<Run> find(String userId, String runId) { return Optional.empty(); }
        @Override public int reconcileAfterRestart(Instant startupAt) {
            reconcileCalls++;
            cutoff = startupAt;
            return 1;
        }
    }
}
