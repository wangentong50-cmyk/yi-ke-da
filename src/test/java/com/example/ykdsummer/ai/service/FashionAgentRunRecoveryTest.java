package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.AgentRunStore;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FashionAgentRunRecoveryTest {

    @Test
    void returnsReadOnlyRecoveryGuidanceForAnInterruptedFollowUp() {
        AgentRunStore.Run run = new AgentRunStore.Run(
                "main-run-1", "user-1", "RECOMMEND_OUTFIT", "PERSONAL_WARDROBE",
                "搭配白色T恤", "FAILED", "RETRIEVING", 4, 3,
                Instant.now().minusSeconds(1), "fashion-agent-v2");
        AgentRunStore store = new StubStore(run, List.of(new AgentRunStore.Step(
                run.runId(), run.userId(), "retriever-1", run.runId(), "RETRIEVER", "TIMED_OUT",
                List.of("candidate-1@v2"), List.of("evidence-1"), "TOOL_TIMEOUT", 1, 1,
                Instant.now().minusSeconds(3), Instant.now().minusSeconds(1))));

        Optional<String> reply = new FashionAgentRunRecovery(store).decideForAction("user-1", "CONTINUE_PLAN").map(FashionAgentRunRecovery.RecoveryDecision::message);

        assertThat(reply).isPresent();
        assertThat(reply.orElseThrow())
                .contains("RETRIEVING")
                .contains("不能据此判断衣物已经入库")
                .contains("operation_id")
                .contains("不会直接重复写入");
    }

    @Test
    void ignoresNormalNewRequestAndLedgerFailure() {
        AgentRunStore.Run run = new AgentRunStore.Run(
                "main-run-2", "user-1", "RECOMMEND_OUTFIT", "", "", "FAILED", "MAIN_AGENT", 0, 0,
                Instant.now(), "fashion-agent-v2");
        assertThat(new FashionAgentRunRecovery(new StubStore(run, List.of()))
                .recover("user-1", "帮我找一件蓝色外套")).isEmpty();
        assertThat(new FashionAgentRunRecovery(new FailingStore())
                .recover("user-1", "继续刚才的任务")).isEmpty();
    }

    @Test
    void classifiesWardrobeRunAsReceiptFirstAndNeverAllowsReplay() {
        AgentRunStore.Run run = new AgentRunStore.Run(
                "intake-run", "user-1", "WARDROBE_INTAKE", "PERSONAL_WARDROBE",
                "把白色T恤加入衣柜", "FAILED", "CONFIRMING", 1, 0,
                Instant.now().minusSeconds(1), "fashion-agent-v2");
        AgentRunStore store = new StubStore(run, List.of(new AgentRunStore.Step(
                run.runId(), run.userId(), "confirm", run.runId(), "MAIN_AGENT", "TIMED_OUT",
                List.of("candidate-1@v2"), List.of("evidence-1"), "TOOL_TIMEOUT", 1, 1,
                Instant.now().minusSeconds(3), Instant.now().minusSeconds(1))));

        FashionAgentRunRecovery.RecoveryDecision decision = new FashionAgentRunRecovery(store)
                .decideForAction("user-1", "CONTINUE_PLAN")
                .orElseThrow();

        assertThat(decision.kind())
                .isEqualTo(FashionAgentRunRecovery.RecoveryDecision.Kind.RECEIPT_LOOKUP_REQUIRED);
        assertThat(decision.receiptLookupRequired()).isTrue();
        assertThat(decision.automaticReplayAllowed()).isFalse();
        assertThat(decision.candidateRefs()).containsExactly("candidate-1@v2");
        assertThat(decision.message()).contains("业务副作用", "operation_id");
    }

    @Test
    void classifiesRecommendationRunAsReadOnlyReplan() {
        AgentRunStore.Run run = new AgentRunStore.Run(
                "recommend-run", "user-1", "RECOMMEND_OUTFIT", "PERSONAL_WARDROBE",
                "根据衣柜搭配", "FAILED", "RETRIEVING", 2, 1,
                Instant.now().minusSeconds(1), "fashion-agent-v2");
        AgentRunStore store = new StubStore(run, List.of(new AgentRunStore.Step(
                run.runId(), run.userId(), "retriever", run.runId(), "RETRIEVER", "SUCCESS",
                List.of("wardrobe-1@v3"), List.of("evidence-2"), "", 1, 1,
                Instant.now().minusSeconds(3), Instant.now().minusSeconds(1))));

        FashionAgentRunRecovery.RecoveryDecision decision = new FashionAgentRunRecovery(store)
                .decideForAction("user-1", "CONTINUE_PLAN")
                .orElseThrow();

        assertThat(decision.kind())
                .isEqualTo(FashionAgentRunRecovery.RecoveryDecision.Kind.READ_ONLY_REPLAN);
        assertThat(decision.receiptLookupRequired()).isFalse();
        assertThat(decision.automaticReplayAllowed()).isFalse();
        assertThat(decision.evidenceIds()).containsExactly("evidence-2");
        assertThat(decision.message()).contains("只读检索/搭配链路");
    }

    @Test
    void requestsClarificationWhenNoRecoverableStepsExist() {
        AgentRunStore.Run run = new AgentRunStore.Run(
                "empty-run", "user-1", "RECOMMEND_OUTFIT", "", "", "FAILED", "PLANNING",
                2, 2, Instant.now().minusSeconds(1), "fashion-agent-v2");

        FashionAgentRunRecovery.RecoveryDecision decision = new FashionAgentRunRecovery(
                new StubStore(run, List.of()))
                .decideForAction("user-1", "CONTINUE_PLAN")
                .orElseThrow();

        assertThat(decision.kind())
                .isEqualTo(FashionAgentRunRecovery.RecoveryDecision.Kind.CLARIFICATION_REQUIRED);
        assertThat(decision.message()).contains("衣物、版本或 operation_id");
    }

    @Test
    void releasesRecoveryClaimWhenStepLedgerReadFails() {
        AgentRunStore.Run run = new AgentRunStore.Run(
                "broken-recovery", "user-1", "RECOMMEND_OUTFIT", "PERSONAL_WARDROBE",
                "搭配白色T恤", "FAILED", "RETRIEVING", 2, 1,
                Instant.now().minusSeconds(1), "fashion-agent-v2");
        ThrowingStepStore store = new ThrowingStepStore(run);

        assertThat(new FashionAgentRunRecovery(store).decideForAction("user-1", "CONTINUE_PLAN"))
                .isEmpty();
        assertThat(store.released).isTrue();
        assertThat(store.releasedVersion).isEqualTo(run.taskVersion() + 1);
    }

    @Test
    void doesNotHijackOtherDomainFollowUpsWhenAnOldFashionRunExists() {
        var run=new AgentRunStore.Run("old","user-1","RECOMMEND_OUTFIT","","","FAILED","RETRIEVING",2,1,Instant.now(),"v1");
        var recovery=new FashionAgentRunRecovery(new StubStore(run,List.of()));
        var planner=org.mockito.Mockito.mock(LlmToolRoutePlanner.class);
        recovery.setSemanticPlanner(planner);
        var json=new com.fasterxml.jackson.databind.ObjectMapper();
        org.mockito.Mockito.when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString()))
            .thenReturn(Optional.of(json.valueToTree(java.util.Map.of("action","OTHER","confidence",.99))));
        assertThat(recovery.decide("user-1","继续刚才创建的提醒")).isEmpty();
        org.mockito.Mockito.when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString()))
            .thenReturn(Optional.of(json.valueToTree(java.util.Map.of("action","CONTINUE_PLAN","confidence",.5))));
        assertThat(recovery.decide("user-1","继续刚才的搭配")).isEmpty();
        org.mockito.Mockito.when(planner.proposeGuideJson(org.mockito.ArgumentMatchers.any(com.example.ykdsummer.ai.service.JsonOutputContract.class),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyString()))
            .thenReturn(Optional.of(json.valueToTree(java.util.Map.of("action","CONTINUE_PLAN","confidence",.99))));
        assertThat(recovery.decide("user-1","按刚才保留的衣服接着做")).isPresent();
        org.mockito.Mockito.clearInvocations(planner);
        assertThat(recovery.decide("storefront:member:one","继续")).isEmpty();
        org.mockito.Mockito.verifyNoInteractions(planner);
    }

    private record StubStore(AgentRunStore.Run run, List<AgentRunStore.Step> steps) implements AgentRunStore {
        @Override public void start(Run value) { }
        @Override public void step(Step value) { }
        @Override public void update(String runId, String userId, String status, String stage) { }
        @Override public Optional<Run> find(String userId, String runId) { return Optional.of(run); }
        @Override public Optional<Run> findLatestUnfinished(String userId) { return Optional.of(run); }
        @Override public boolean claimRecovery(String userId, String runId) { return true; }
        @Override public List<Step> findSteps(String userId, String runId) { return steps; }
    }

    private static final class FailingStore implements AgentRunStore {
        @Override public void start(Run run) { }
        @Override public void step(Step step) { }
        @Override public void update(String runId, String userId, String status, String stage) { }
        @Override public Optional<Run> find(String userId, String runId) { throw new IllegalStateException("db down"); }
        @Override public Optional<Run> findLatestUnfinished(String userId) { throw new IllegalStateException("db down"); }
    }

    private static final class ThrowingStepStore implements AgentRunStore {
        private final Run run;
        private boolean released;
        private int releasedVersion;

        private ThrowingStepStore(Run run) {
            this.run = run;
        }

        @Override public void start(Run value) { }
        @Override public void step(Step value) { }
        @Override public void update(String runId, String userId, String status, String stage) { }
        @Override public Optional<Run> find(String userId, String runId) { return Optional.of(run); }
        @Override public Optional<Run> findLatestUnfinished(String userId) { return Optional.of(run); }
        @Override public boolean claimRecovery(String userId, String runId, int expectedTaskVersion) { return true; }
        @Override public List<Step> findSteps(String userId, String runId) {
            throw new IllegalStateException("step ledger unavailable");
        }
        @Override public boolean releaseRecovery(String userId, String runId, String status, String stage,
                int expectedTaskVersion) {
            released = true;
            releasedVersion = expectedTaskVersion;
            return true;
        }
    }
}
