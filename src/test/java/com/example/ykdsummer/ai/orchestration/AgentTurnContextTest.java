package com.example.ykdsummer.ai.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class AgentTurnContextTest {

    @Test
    void nestedScopesRestoreThePreviousTurnAndNeverExposeRawUserId() {
        AgentTurnContext outer = AgentTurnContext.create(
                "managed:bot:user-open-id", "batch-outer", 7, "ilink", null);
        AgentTurnContext inner = AgentTurnContext.create(
                "managed:bot:another-user", "batch-inner", 1, "test", null);

        try (AgentTurnContextHolder.Scope ignored = AgentTurnContextHolder.open(outer)) {
            assertThat(AgentTurnContextHolder.current()).contains(outer);
            try (AgentTurnContextHolder.Scope nested = AgentTurnContextHolder.open(inner)) {
                assertThat(AgentTurnContextHolder.current()).contains(inner);
            }
            assertThat(AgentTurnContextHolder.current()).contains(outer);
        }

        assertThat(AgentTurnContextHolder.current()).isEmpty();
        assertThat(outer.userHash()).hasSize(12).doesNotContain("user-open-id");
        assertThat(outer.toString()).doesNotContain("user-open-id");
    }

    @Test
    void recordsAnonymousStructuredEventsAndMicrometerMetrics() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        AgentTurnTraceRecorder recorder = new AgentTurnTraceRecorder(meters, 100);
        List<AgentTurnContext.Phase> observed = new ArrayList<>();
        AgentTurnContext context = AgentTurnContext.create(
                "raw-user", "batch-1", 3, "ilink-managed", observed::add);

        try (AgentTurnContextHolder.Scope ignored = AgentTurnContextHolder.open(context)) {
            AgentTurnContextHolder.transition(AgentTurnContext.Phase.TOOL_EXECUTING);
            recorder.phase(AgentTurnContext.Phase.TOOL_EXECUTING, "inspect_image");
            recorder.route("WARDROBE_INTAKE", AgentToolCatalog.Risk.EXTERNAL_SIDE_EFFECT, 8);
            recorder.tool("inspect_image", true, 12);
            recorder.task("child-1", "root-1", AgentTaskContract.Role.RETRIEVER,
                    "SUCCESS", true, 18);
            recorder.model("chat-completions", true, 25, "completed");
            recorder.send(true, 3, "sent");
        }

        assertThat(observed).containsExactly(AgentTurnContext.Phase.TOOL_EXECUTING);
        assertThat(recorder.eventsForTrace(context.traceId()))
                .hasSize(6)
                .allSatisfy(event -> {
                    assertThat(event.batchId()).isEqualTo("batch-1");
                    assertThat(event.generation()).isEqualTo(3);
                    assertThat(event.userHash()).doesNotContain("raw-user");
                });
        assertThat(meters.get("agent.route.decisions").counter().count()).isEqualTo(1.0);
        assertThat(meters.get("agent.tool.duration").timer().count()).isEqualTo(1);
        assertThat(meters.get("agent.child.tasks").counter().count()).isEqualTo(1.0);
    }
}
