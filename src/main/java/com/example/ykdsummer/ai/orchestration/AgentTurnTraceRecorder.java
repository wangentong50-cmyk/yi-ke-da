package com.example.ykdsummer.ai.orchestration;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Bounded, anonymous turn event buffer plus low-cardinality Micrometer metrics. */
@Component
public class AgentTurnTraceRecorder {
    private static final int DEFAULT_MAX_EVENTS = 5_000;

    private final MeterRegistry meters;
    private final int maxEvents;
    private final ConcurrentLinkedDeque<Event> events = new ConcurrentLinkedDeque<>();
    private com.example.ykdsummer.fashion.application.FashionDecisionEvidenceStore durable;
    @Autowired(required=false)
    void setDurable(com.example.ykdsummer.fashion.application.FashionDecisionEvidenceStore value){durable=value;}

    @Autowired
    public AgentTurnTraceRecorder(ObjectProvider<MeterRegistry> meters) {
        this(meters.getIfUnique(), DEFAULT_MAX_EVENTS);
    }

    AgentTurnTraceRecorder(MeterRegistry meters, int maxEvents) {
        this.meters = meters;
        this.maxEvents = Math.max(100, maxEvents);
    }

    public void phase(AgentTurnContext.Phase phase, String reasonCode) {
        AgentTurnContextHolder.current().ifPresent(context -> {
            append(Event.phase(context, phase, safe(reasonCode)));
            if (meters != null) meters.counter("agent.turn.events", "phase", phase.name()).increment();
        });
    }

    public void route(String reasonCode, AgentToolCatalog.Risk risk, int selectedToolCount) {
        AgentTurnContextHolder.current().ifPresent(context -> {
            append(Event.route(context, safe(reasonCode), risk == null ? "UNKNOWN" : risk.name(), selectedToolCount));
            if (meters != null) meters.counter(
                    "agent.route.decisions", "reason", safe(reasonCode),
                    "risk", risk == null ? "UNKNOWN" : risk.name()).increment();
        });
    }

    public void tool(String toolName, boolean succeeded, long durationMs) {
        AgentTurnContextHolder.current().ifPresent(context -> {
            append(Event.operation(context, "TOOL", safe(toolName), succeeded, durationMs));
            recordTimer("agent.tool.duration", "tool", safe(toolName), succeeded, durationMs);
        });
    }

    public void model(String protocol, boolean succeeded, long durationMs, String reasonCode) {
        AgentTurnContextHolder.current().ifPresent(context -> {
            append(Event.operation(context, "MODEL", safe(reasonCode), succeeded, durationMs));
            recordTimer("agent.model.duration", "protocol", safe(protocol), succeeded, durationMs);
        });
    }

    public void send(boolean succeeded, long durationMs, String reasonCode) {
        AgentTurnContextHolder.current().ifPresent(context -> {
            append(Event.operation(context, "SEND", safe(reasonCode), succeeded, durationMs));
            recordTimer("agent.send.duration", "channel", context.channel(), succeeded, durationMs);
        });
    }

    /** Records a bounded child-task lifecycle without storing prompts or private chain-of-thought. */
    public void task(
            String taskId,
            String parentTaskId,
            AgentTaskContract.Role role,
            String status,
            boolean succeeded,
            long durationMs
    ) {
        AgentTurnContextHolder.current().ifPresent(context -> {
            String operation = safe(role == null ? "UNKNOWN" : role.name())
                    + ":" + safe(taskId) + ":" + safe(parentTaskId);
            append(Event.operation(context, "TASK", operation, succeeded, durationMs));
            if (meters != null) {
                meters.counter("agent.child.tasks", "role", safe(role == null ? "UNKNOWN" : role.name()),
                        "status", safe(status), "outcome", succeeded ? "success" : "failure").increment();
            }
        });
    }

    public List<Event> eventsForTrace(String traceId) {
        if (traceId == null || traceId.isBlank()) return List.of();
        return events.stream().filter(event -> traceId.equals(event.traceId())).toList();
    }

    public List<Event> recentEvents() {
        return List.copyOf(new ArrayList<>(events));
    }

    private void append(Event event) {
        events.addLast(event);
        if(durable!=null) durable.record("AGENT_"+event.type(),event,event.durationMs(),0);
        while (events.size() > maxEvents) events.pollFirst();
    }

    private void recordTimer(String metric, String key, String value, boolean succeeded, long durationMs) {
        if (meters == null) return;
        Timer.builder(metric)
                .tag(key, value)
                .tag("outcome", succeeded ? "success" : "failure")
                .register(meters)
                .record(Duration.ofMillis(Math.max(0, durationMs)));
    }

    private static String safe(String value) {
        return value == null || value.isBlank() ? "UNKNOWN" : value;
    }

    public record Event(
            String traceId,
            String batchId,
            long generation,
            String channel,
            String userHash,
            String type,
            String phase,
            String reasonCode,
            String operation,
            boolean succeeded,
            long durationMs,
            int selectedToolCount,
            Instant occurredAt
    ) {
        static Event phase(AgentTurnContext context, AgentTurnContext.Phase phase, String reason) {
            return base(context, "PHASE", phase.name(), reason, "", true, 0, 0);
        }

        static Event route(AgentTurnContext context, String reason, String risk, int count) {
            return base(context, "ROUTE", "", reason, risk, true, 0, Math.max(0, count));
        }

        static Event operation(
                AgentTurnContext context, String type, String operation, boolean succeeded, long durationMs
        ) {
            return base(context, type, "", "", operation, succeeded, Math.max(0, durationMs), 0);
        }

        private static Event base(
                AgentTurnContext context,
                String type,
                String phase,
                String reason,
                String operation,
                boolean succeeded,
                long durationMs,
                int selectedToolCount
        ) {
            return new Event(context.traceId(), context.batchId(), context.generation(), context.channel(),
                    context.userHash(), type, phase, reason, operation, succeeded, durationMs,
                    selectedToolCount, Instant.now());
        }
    }
}
