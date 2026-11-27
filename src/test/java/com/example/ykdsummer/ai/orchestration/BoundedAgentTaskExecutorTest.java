package com.example.ykdsummer.ai.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class BoundedAgentTaskExecutorTest {
    @Test void propagatesJourneyRequestAndVisualPolicyAndCleansReusedThreadAfterFailure() {
        var deadline=Instant.now().plusSeconds(20);
        var root=AgentTaskContract.root("root",Set.of(),Set.of(),3,0,deadline);
        var child=AgentTaskContract.child(root,"child",AgentTaskContract.Role.RETRIEVER,Set.of(),Set.of(),1,0,deadline);
        try(var worker=Executors.newSingleThreadExecutor()) {
            var executor=new BoundedAgentTaskExecutor(worker);
            try(var prefs=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open("alice","journey-a","request-a");
                var visual=com.example.ykdsummer.fashion.application.VisualRecommendationContext.open(
                    new com.example.ykdsummer.fashion.application.VisualRecommendationContext.State(Set.of("a"),g->false,"COMMUTE"))) {
                assertThat(executor.submit(child,()->{
                    var observed=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.current();
                    assertThat(observed.userId()).isEqualTo("alice");assertThat(observed.journeyId()).isEqualTo("journey-a");
                    assertThat(observed.requestId()).isEqualTo("request-a");
                    assertThat(com.example.ykdsummer.fashion.application.VisualRecommendationContext.occasion()).isEqualTo("COMMUTE");
                    assertThat(com.example.ykdsummer.fashion.application.VisualRecommendationContext.accepts(null)).isFalse();
                    return true;
                }).join()).isTrue();
                assertThatThrownBy(()->executor.submit(child,()->{throw new IllegalStateException("test failure");}).join()).isInstanceOf(CompletionException.class);
            }
            executor.submit(child,()->{
                assertThat(com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.current()).isNull();
                assertThat(com.example.ykdsummer.fashion.application.VisualRecommendationContext.active()).isFalse();return true;
            }).join();
            try(var prefs=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open("bob","journey-b","request-b")) {
                executor.submit(child,()->{
                    assertThat(com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.journeyFor("alice")).isEmpty();
                    assertThat(com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.journeyFor("bob")).isEqualTo("journey-b");
                    assertThat(com.example.ykdsummer.fashion.application.VisualRecommendationContext.active()).isFalse();return true;
                }).join();
            }
        }
    }
    private static final Instant DEADLINE = Instant.parse("2030-01-01T00:00:00Z");

    @Test
    void propagatesSharedBudgetTurnAndUserScopeToChildThread() {
        AgentTaskContract parent = AgentTaskContract.root(
                "root", Set.of("get_current_weather"), Set.of("e1"), 3, 2, DEADLINE);
        AgentTaskContract child = AgentTaskContract.child(
                parent, "child", AgentTaskContract.Role.RETRIEVER,
                Set.of("get_current_weather"), Set.of("e1"), 1, 1, DEADLINE);
        AgentExecutionBudget budget = new AgentExecutionBudget(3, 2);
        AgentTurnContext turn = AgentTurnContext.create(
                "user-1", "batch-1", 2, "test", null);

        try (var executor = Executors.newSingleThreadExecutor();
             AgentExecutionBudgetHolder.Scope budgetScope = AgentExecutionBudgetHolder.open(budget);
             AgentTurnContextHolder.Scope turnScope = AgentTurnContextHolder.open(turn);
             AgentSessionContext.Scope sessionScope = AgentSessionContext.open(
                     new AgentSessionContext.Snapshot("user-1", "session-1", "查天气"))) {
            BoundedAgentTaskExecutor tasks = new BoundedAgentTaskExecutor(
                    executor, Clock.fixed(Instant.parse("2029-12-31T23:59:59Z"), ZoneOffset.UTC));
            String observed = tasks.submit(child, () -> {
                assertThat(AgentExecutionBudgetHolder.current()).containsSame(budget);
                assertThat(AgentTurnContextHolder.current()).containsSame(turn);
                assertThat(AgentSessionContext.currentUserId()).isEqualTo("user-1");
                assertThat(AgentSessionContext.currentRequest()).isEqualTo("查天气");
                return "evidence";
            }).join();

            assertThat(observed).isEqualTo("evidence");
            assertThat(AgentExecutionBudgetHolder.current()).containsSame(budget);
            assertThat(AgentSessionContext.currentUserId()).isEqualTo("user-1");
        }
    }

    @Test
    void rejectsExpiredTaskBeforeWorkRuns() {
        AgentTaskContract parent = AgentTaskContract.root(
                "root", Set.of(), Set.of(), 1, 0, DEADLINE);
        AgentTaskContract child = AgentTaskContract.child(
                parent, "expired", AgentTaskContract.Role.CRITIC,
                Set.of(), Set.of(), 1, 0, DEADLINE);
        try (var executor = Executors.newSingleThreadExecutor()) {
            BoundedAgentTaskExecutor tasks = new BoundedAgentTaskExecutor(
                    executor, Clock.fixed(DEADLINE, ZoneOffset.UTC));
            var result = tasks.submit(child, () -> {
                throw new AssertionError("expired child must not run");
            });

            try {
                result.join();
            } catch (CompletionException exception) {
                assertThat(exception.getCause())
                        .isInstanceOf(AgentTaskDeadlineExceededException.class);
            }
            assertThat(result).isCompletedExceptionally();
        }
    }

    @Test
    void enforcesChildLocalModelBudgetWithoutResettingParentBudget() {
        AgentTaskContract parent = AgentTaskContract.root(
                "root", Set.of(), Set.of(), 8, 2, DEADLINE);
        AgentTaskContract child = AgentTaskContract.child(
                parent, "child", AgentTaskContract.Role.STYLIST,
                Set.of(), Set.of(), 1, 0, DEADLINE);
        AgentExecutionBudget shared = new AgentExecutionBudget(8, 2);

        try (var executor = Executors.newSingleThreadExecutor();
             AgentExecutionBudgetHolder.Scope budget = AgentExecutionBudgetHolder.open(shared)) {
            BoundedAgentTaskExecutor tasks = new BoundedAgentTaskExecutor(
                    executor, Clock.fixed(Instant.parse("2029-12-31T23:59:59Z"), ZoneOffset.UTC));
            String observed = tasks.submit(child, () -> {
                assertThat(AgentExecutionBudgetHolder.tryReserveTaskModelRequest()).isTrue();
                assertThat(AgentExecutionBudgetHolder.tryReserveTaskModelRequest()).isFalse();
                assertThat(AgentExecutionBudgetHolder.current()).containsSame(shared);
                return "ok";
            }).join();

            assertThat(observed).isEqualTo("ok");
            assertThat(shared.modelRequestsUsed()).isZero();
        }
    }
}
