package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.orchestration.AgentToolCatalog;
import com.example.ykdsummer.ai.orchestration.AgentTurnContext;
import com.example.ykdsummer.ai.orchestration.AgentTurnContextHolder;
import com.example.ykdsummer.ai.orchestration.AgentTurnTraceRecorder;
import java.util.function.Supplier;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

/** Adds consistent execution traces around every Spring AI Tool callback. */
final class TracingToolCallback implements ToolCallback {

    private final ToolCallback delegate;
    private final AiTraceLogger trace;
    private final RealtimeEvidenceAugmenter realtimeEvidenceAugmenter;
    private final UsageEventRecorder usageEvents;
    private final AgentTurnTraceRecorder turnTraces;
    private final com.example.ykdsummer.ai.tool.ToolArtifactCollector artifacts;

    TracingToolCallback(ToolCallback delegate, AiTraceLogger trace) {
        this(delegate, trace, null, UsageEventRecorder.disabled(), null);
    }

    TracingToolCallback(
            ToolCallback delegate,
            AiTraceLogger trace,
            RealtimeEvidenceAugmenter realtimeEvidenceAugmenter
    ) {
        this(delegate, trace, realtimeEvidenceAugmenter, UsageEventRecorder.disabled(), null);
    }

    TracingToolCallback(
            ToolCallback delegate,
            AiTraceLogger trace,
            RealtimeEvidenceAugmenter realtimeEvidenceAugmenter,
            UsageEventRecorder usageEvents
    ) {
        this(delegate, trace, realtimeEvidenceAugmenter, usageEvents, null);
    }

    TracingToolCallback(
            ToolCallback delegate,
            AiTraceLogger trace,
            RealtimeEvidenceAugmenter realtimeEvidenceAugmenter,
            UsageEventRecorder usageEvents,
            AgentTurnTraceRecorder turnTraces
    ) {
        this(delegate,trace,realtimeEvidenceAugmenter,usageEvents,turnTraces,null);
    }
    TracingToolCallback(ToolCallback delegate,AiTraceLogger trace,RealtimeEvidenceAugmenter realtimeEvidenceAugmenter,
            UsageEventRecorder usageEvents,AgentTurnTraceRecorder turnTraces,com.example.ykdsummer.ai.tool.ToolArtifactCollector artifacts) {
        this.delegate = delegate;
        this.trace = trace;
        this.realtimeEvidenceAugmenter = realtimeEvidenceAugmenter;
        this.usageEvents = usageEvents == null ? UsageEventRecorder.disabled() : usageEvents;
        this.turnTraces = turnTraces;
        this.artifacts=artifacts;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    @Override
    public String call(String toolInput) {
        return traceCall(toolInput, () -> delegate.call(toolInput));
    }

    @Override
    public String call(String toolInput, ToolContext toolContext) {
        return traceCall(toolInput, () -> delegate.call(toolInput, toolContext));
    }

    private String traceCall(String toolInput, Supplier<String> operation) {
        String toolName = getToolDefinition().name();
        long startedAt = System.nanoTime();
        String callId=com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.id();
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("TOOL_INPUT",java.util.Map.of("toolCallId",callId,"tool",toolName,"arguments",com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.json(toolInput)));
        AgentTurnContextHolder.transition(AgentTurnContext.Phase.TOOL_EXECUTING);
        if (turnTraces != null) turnTraces.phase(AgentTurnContext.Phase.TOOL_EXECUTING, toolName);
        trace.toolCall(toolName, toolInput);
        int evidenceStart=artifacts==null?0:artifacts.evidenceSnapshot().size();
        try {
            String result = realtimeEvidenceAugmenter == null
                    ? operation.get()
                    : realtimeEvidenceAugmenter.augment(toolName, toolInput, operation);
            long durationMs = elapsedMillis(startedAt);
            com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("TOOL_OUTPUT",java.util.Map.of("toolCallId",callId,"tool",toolName,"state","RETURNED","elapsedMs",durationMs,"output",com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.json(result)));
            trace.toolResult(toolName, result, durationMs);
            usageEvents.recordTool(AgentSessionContext.currentUserId(), toolName, true, durationMs);
            if (turnTraces != null) turnTraces.tool(toolName, true, durationMs);
            AgentToolCatalog.find(toolName)
                    .filter(definition -> definition.executionMode() == AgentToolCatalog.ExecutionMode.ASYNC_TASK)
                    .ifPresent(ignored -> {
                        var evidence=artifacts==null?java.util.List.<com.example.ykdsummer.ai.model.ToolExecutionEvidence>of():artifacts.evidenceSnapshot();
                        var added=evidence.subList(Math.min(evidenceStart,evidence.size()),evidence.size());
                        boolean rejected=added.stream().anyMatch(e->"TASK_REJECTED".equals(e.kind()));
                        boolean pending=!rejected&&added.stream().anyMatch(e->e.count()>0&&e.provesTask()
                            &&java.util.Set.of("RUNNING","QUEUED","PENDING","UNKNOWN","SUBMITTED").contains(e.state()));
                        boolean completed=!rejected&&added.stream().anyMatch(e->e.count()>0&&e.provesTask()&&"SUCCEEDED".equals(e.state()));
                        String outcome=rejected?"TASK_SUBMISSION_REJECTED":pending?"WAITING_ASYNC_TASK":completed?"TASK_COMPLETED":"TASK_NOT_SUBMITTED";
                        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.outcome(outcome);
                        var phase=pending?AgentTurnContext.Phase.WAITING_ASYNC_TASK:AgentTurnContext.Phase.RESPONDING;
                        AgentTurnContextHolder.transition(phase);
                        if(turnTraces!=null)turnTraces.phase(phase,toolName);
                        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("ASYNC_TOOL_OUTCOME",java.util.Map.of("tool",toolName,"state",outcome,"newEvidence",added));
                    });
            return result;
        } catch (RuntimeException exception) {
            long durationMs = elapsedMillis(startedAt);
            com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("TOOL_FAILURE",java.util.Map.of("toolCallId",callId,"tool",toolName,"elapsedMs",durationMs,"failure",com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.failure(exception)));
            trace.toolFailure(toolName, exception, durationMs);
            usageEvents.recordTool(AgentSessionContext.currentUserId(), toolName, false, durationMs);
            if (turnTraces != null) turnTraces.tool(toolName, false, durationMs);
            throw exception;
        }
    }

    private static long elapsedMillis(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }
}
