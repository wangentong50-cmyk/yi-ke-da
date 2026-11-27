package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.orchestration.AgentTurnContext;
import com.example.ykdsummer.ai.orchestration.AgentTurnContextHolder;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

class TracingToolCallbackTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"NONE","REJECTED","SUCCEEDED","RUNNING","ZERO"})
    void asyncStateRequiresANewReceiptFromThisCallRatherThanAToolNameOrEarlierReceipt(String state) {
        var artifacts=new com.example.ykdsummer.ai.tool.ToolArtifactCollector();artifacts.begin("user");
        artifacts.recordEvidence(com.example.ykdsummer.ai.model.ToolExecutionEvidence.taskCreated("previous_tool","RUNNING",1));
        var delegate=mock(ToolCallback.class);var definition=mock(ToolDefinition.class);when(delegate.getToolDefinition()).thenReturn(definition);when(definition.name()).thenReturn("virtual_try_on_temporary_outfit");
        when(delegate.call("{}")).thenAnswer(inv->{
            if(state.equals("REJECTED"))artifacts.recordEvidence(com.example.ykdsummer.ai.model.ToolExecutionEvidence.taskRejected("virtual_try_on_selected_outfit","GARMENT_SOURCE_CHANGED"));
            if(state.equals("RUNNING")||state.equals("SUCCEEDED"))artifacts.recordEvidence(com.example.ykdsummer.ai.model.ToolExecutionEvidence.taskStatusRead("virtual_try_on_selected_outfit",state,1));
            if(state.equals("ZERO"))artifacts.recordEvidence(com.example.ykdsummer.ai.model.ToolExecutionEvidence.taskStatusRead("virtual_try_on_selected_outfit","RUNNING",0));
            return "result";
        });
        var phases=new ArrayList<AgentTurnContext.Phase>();var records=new ArrayList<Object>();
        try(var diagnostic=com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.open("r","j",(k,v)->{if(k.equals("ASYNC_TOOL_OUTCOME"))records.add(v);});
                var scope=AgentTurnContextHolder.open(AgentTurnContext.create("user","batch",1,"test",phases::add))) {
            new TracingToolCallback(delegate,AiTraceLogger.disabled(),null,UsageEventRecorder.disabled(),null,artifacts).call("{}");
            String expected=switch(state){case "RUNNING"->"WAITING_ASYNC_TASK";case "SUCCEEDED"->"TASK_COMPLETED";case "REJECTED"->"TASK_SUBMISSION_REJECTED";default->"TASK_NOT_SUBMITTED";};
            assertThat(com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.outcome()).isEqualTo(expected);
        }
        assertThat(phases).containsExactly(AgentTurnContext.Phase.TOOL_EXECUTING,state.equals("RUNNING")?AgentTurnContext.Phase.WAITING_ASYNC_TASK:AgentTurnContext.Phase.RESPONDING);
        assertThat(records).hasSize(1);artifacts.discard();
    }

    @Test
    void recordsToolArgumentsResultAndDuration() {
        ToolCallback delegate = mock(ToolCallback.class);
        ToolDefinition definition = mock(ToolDefinition.class);
        AiTraceLogger trace = mock(AiTraceLogger.class);
        UsageEventRecorder usage = mock(UsageEventRecorder.class);
        when(delegate.getToolDefinition()).thenReturn(definition);
        when(definition.name()).thenReturn("search_web");
        when(delegate.call("{\"query\":\"汇率\"}")).thenReturn("结果");

        AgentSessionContext.set("managed:instance-1:wechat-user", "chat");
        String result;
        try {
            result = new TracingToolCallback(delegate, trace, null, usage).call("{\"query\":\"汇率\"}");
        } finally {
            AgentSessionContext.clear();
        }

        assertThat(result).isEqualTo("结果");
        verify(trace).toolCall("search_web", "{\"query\":\"汇率\"}");
        verify(trace).toolResult(eq("search_web"), eq("结果"), anyLong());
        verify(usage).recordTool(eq("managed:instance-1:wechat-user"), eq("search_web"), eq(true), anyLong());
    }

    @Test
    void recordsToolFailuresBeforePropagatingThem() {
        ToolCallback delegate = mock(ToolCallback.class);
        ToolDefinition definition = mock(ToolDefinition.class);
        AiTraceLogger trace = mock(AiTraceLogger.class);
        UsageEventRecorder usage = mock(UsageEventRecorder.class);
        IllegalStateException failure = new IllegalStateException("offline");
        when(delegate.getToolDefinition()).thenReturn(definition);
        when(definition.name()).thenReturn("search_web");
        when(delegate.call("{}")).thenThrow(failure);

        AgentSessionContext.set("managed:instance-2:wechat-user", "chat");
        try {
            assertThatThrownBy(() -> new TracingToolCallback(delegate, trace, null, usage).call("{}"))
                    .isSameAs(failure);
        } finally {
            AgentSessionContext.clear();
        }

        verify(trace).toolFailure(eq("search_web"), eq(failure), anyLong());
        verify(usage).recordTool(eq("managed:instance-2:wechat-user"), eq("search_web"), eq(false), anyLong());
    }

    @Test
    void asyncCatalogToolAdvancesTheRealTurnLifecycle() {
        ToolCallback delegate = mock(ToolCallback.class);
        ToolDefinition definition = mock(ToolDefinition.class);
        when(delegate.getToolDefinition()).thenReturn(definition);
        when(definition.name()).thenReturn("generate_image");
        var artifacts=new com.example.ykdsummer.ai.tool.ToolArtifactCollector();artifacts.begin("user");
        when(delegate.call("{}" )).thenAnswer(inv->{artifacts.recordEvidence(com.example.ykdsummer.ai.model.ToolExecutionEvidence.taskCreated("generate_image","RUNNING",1));return "task submitted";});
        List<AgentTurnContext.Phase> phases = new ArrayList<>();
        AgentTurnContext context = AgentTurnContext.create(
                "user", "batch", 1, "test", phases::add);

        try (AgentTurnContextHolder.Scope ignored = AgentTurnContextHolder.open(context)) {
            assertThat(new TracingToolCallback(
                    delegate, AiTraceLogger.disabled(), null, UsageEventRecorder.disabled(),null,artifacts).call("{}"))
                    .isEqualTo("task submitted");
        }

        assertThat(phases).containsExactly(
                AgentTurnContext.Phase.TOOL_EXECUTING,
                AgentTurnContext.Phase.WAITING_ASYNC_TASK);
    }
}
