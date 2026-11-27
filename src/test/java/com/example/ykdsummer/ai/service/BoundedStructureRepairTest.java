package com.example.ykdsummer.ai.service;
import com.example.ykdsummer.ai.orchestration.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
class BoundedStructureRepairTest {
    @Test void distinctFieldErrorsCanUseTheThirdBoundedAttempt(){
        var planner=mock(LlmToolRoutePlanner.class);var valid=mock(LlmToolRoutePlanner.Plan.class);
        when(planner.plan(anyString(),anyString(),anyList(),anyList(),anyInt())).thenReturn(Optional.empty(),Optional.empty(),Optional.of(valid));
        when(planner.lastRejection()).thenReturn("unsupported attribute PALETTE","unsupported STYLE LIVELY");
        var budget=new AgentExecutionBudget(8,8);
        try(var scope=AgentExecutionBudgetHolder.open(budget)){
            assertThat(BoundedRoutePlanRecovery.plan(planner,"四套鲜亮穿搭","request",List.of(),List.of(),0,BoundedRoutePlanRecovery.Phase.INITIAL)).contains(valid);
            assertThat(budget.correctionsUsed()).isEqualTo(2);
        }
        verify(planner,times(3)).plan(anyString(),anyString(),anyList(),anyList(),anyInt());
    }
    @Test void identicalFailureStopsWithoutRepeatingTheSameRepair(){
        var planner=mock(LlmToolRoutePlanner.class);when(planner.lastRejection()).thenReturn("unchanged field error");
        try(var scope=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,8))){
            assertThat(BoundedRoutePlanRecovery.plan(planner,"request","request",List.of(),List.of(),0,BoundedRoutePlanRecovery.Phase.INITIAL)).isEmpty();
        }
        verify(planner,times(2)).plan(anyString(),anyString(),anyList(),anyList(),anyInt());
    }
}
