package com.example.ykdsummer.ai.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class AgentExecutionBudgetTest {
    @Test void expiredRequestCannotStartAnotherModelOrToolRoundAndNestedLimitsCannotRefreshClock() {
        var deadline=java.time.Instant.now().minusSeconds(1);
        var budget=new AgentExecutionBudget(8,8).limitDeadline(deadline);
        budget.limitDeadline(java.time.Instant.now().plusSeconds(150));
        assertThat(budget.deadline()).isEqualTo(deadline);
        assertThat(budget.remainingTimeMillis()).isZero();
        assertThat(budget.tryReserveModelRequest()).isFalse();
        assertThat(budget.tryReserveToolRound()).isFalse();
        assertThat(budget.modelRequestsUsed()).isZero();
        assertThat(budget.toolRoundsUsed()).isZero();
    }
    @Test
    void shortWorkflowPromotionPreservesConsumedCallsAndExtendsBothLimits() {
        var budget = AgentExecutionBudget.forRequest("保留上衣换条裤子再试穿", List.of(), List.of());
        assertThat(budget.tryReserveModelRequest()).isTrue();
        assertThat(budget.tryReserveToolRound()).isTrue();
        assertThat(budget.ensureWorkflowCapacity(8, 8)).isTrue();
        assertThat(budget.remainingModelRequests()).isEqualTo(7);
        assertThat(budget.remainingToolRounds()).isEqualTo(7);
        assertThat(budget.ensureWorkflowCapacity(9, 8)).isFalse();
        assertThat(budget.ensureWorkflowCapacity(8, 9)).isFalse();
        assertThat(budget.maxToolRounds()).isEqualTo(8);
    }

    @Test
    void explicitCustomBudgetCannotBeExpandedByRoutePromotion() {
        var budget = new AgentExecutionBudget(2, 2);
        assertThat(budget.ensureWorkflowCapacity(8, 8)).isFalse();
        assertThat(budget.maxModelRequests()).isEqualTo(2);
        assertThat(budget.maxToolRounds()).isEqualTo(2);
    }
    @Test
    void simpleRequestsUseSmallerParentBudgetAndComplexRequestsGetMoreRoom() {
        AgentExecutionBudget simple = AgentExecutionBudget.forRequest("你好", List.of(), List.of());
        AgentExecutionBudget complex = AgentExecutionBudget.forRequest("请分析这张图片并给出多约束穿搭方案", List.of("image"), List.of());

        assertThat(simple.maxModelRequests()).isEqualTo(4);
        assertThat(simple.maxToolRounds()).isEqualTo(4);
        assertThat(complex.maxModelRequests()).isEqualTo(8);
        assertThat(complex.maxToolRounds()).isEqualTo(8);
    }

    @Test
    void recommendationRouteCanExpandOnlyWithinTheLearningCap() {
        AgentExecutionBudget budget = AgentExecutionBudget.forRequest("用我的衣柜搭配", List.of(), List.of());

        assertThat(budget.ensureModelRequestCapacity(6)).isTrue();
        assertThat(budget.maxModelRequests()).isEqualTo(6);
        assertThat(budget.ensureModelRequestCapacity(9)).isFalse();
        assertThat(budget.maxModelRequests()).isEqualTo(6);
    }

    @Test
    void reservationsAreAtomicAndCannotCrossTheParentLimit() {
        AgentExecutionBudget budget = new AgentExecutionBudget(2, 2);

        assertThat(budget.tryReserveModelRequest()).isTrue();
        assertThat(budget.tryReserveModelRequest()).isTrue();
        assertThat(budget.tryReserveModelRequest()).isFalse();
        assertThat(budget.tryReserveToolRound()).isTrue();
        assertThat(budget.tryReserveToolRound()).isTrue();
        assertThat(budget.tryReserveToolRound()).isFalse();
    }

    @Test
    void holderRestoresThePreviousBudgetForNestedCalls() {
        AgentExecutionBudget outer = new AgentExecutionBudget(2, 2);
        AgentExecutionBudget inner = new AgentExecutionBudget(1, 1);

        try (AgentExecutionBudgetHolder.Scope ignored = AgentExecutionBudgetHolder.open(outer)) {
            assertThat(AgentExecutionBudgetHolder.current()).contains(outer);
            try (AgentExecutionBudgetHolder.Scope nested = AgentExecutionBudgetHolder.open(inner)) {
                assertThat(AgentExecutionBudgetHolder.current()).contains(inner);
            }
            assertThat(AgentExecutionBudgetHolder.current()).contains(outer);
        }
        assertThat(AgentExecutionBudgetHolder.current()).isEmpty();
    }
}
