package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.evaluation.AgentReplayFixtures;
import com.example.ykdsummer.ai.evaluation.AgentReplayRunner;
import com.example.ykdsummer.ai.orchestration.ToolRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

class FashionAgentReplayAdapterTest {

    @Test
    void drivesTheRealReadOnlyMultiAgentOrchestratorInShadowMode() {
        ChatModel model = mock(ChatModel.class);
        AtomicInteger calls = new AtomicInteger();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> switch (calls.getAndIncrement()) {
            case 0 -> response("{\"roles\":[\"WARDROBE_RETRIEVER\",\"REFERENCE_RETRIEVER\",\"STYLIST\",\"CRITIC\"]}");
            case 1, 2 -> response("{\"status\":\"SUCCESS\",\"candidateRefs\":[{\"candidateId\":\"candidate-1\",\"assetVersion\":1}],\"evidenceIds\":[],\"summary\":\"检索到候选\"}");
            case 3 -> response("{\"status\":\"SUCCESS\",\"candidateRefs\":[\"candidate-1@v1\"],\"evidenceIds\":[],\"summary\":\"完成搭配\"}");
            default -> response("{\"decision\":\"PASS\",\"candidateIndexes\":[0],\"issues\":[],\"warnings\":[]}");
        });
        ToolRegistry registry = mock(ToolRegistry.class);
        ToolCallback wardrobeSearch = callback("search_wardrobe", "candidate-1 assetVersion=1");
        ToolCallback referenceSearch = callback("search_fashion_references", "candidate-1 assetVersion=1");
        when(registry.allToolCallbacks()).thenReturn(List.of(wardrobeSearch, referenceSearch));
        ExecutorService workers = Executors.newFixedThreadPool(2);
        FashionMultiAgentOrchestrator orchestrator = new FashionMultiAgentOrchestrator(
                model, registry, null, new ObjectMapper(), workers);
        try {
            var testCase = AgentReplayFixtures.mainWorkflow().stream()
                    .filter(value -> value.caseId().equals("cross-source-recommendation"))
                    .findFirst().orElseThrow();
            var result = AgentReplayRunner.run(List.of(testCase),
                    new FashionAgentReplayAdapter(orchestrator)::observe);

            // The fake ChatModel does not emit tool-call messages, so the
            // orchestrator correctly refuses its unbacked candidate claims.
            // The important assertion is that the real delegation path and
            // evidence guard ran, not that a model-only claim was accepted.
            assertThat(result.report().passedCases()).isZero();
            assertThat(result.report().evidenceViolations()).isEqualTo(1);
            assertThat(result.report().forbiddenWrites()).isZero();
            assertThat(result.observations()).hasSize(1);
            assertThat(result.observations().getFirst().roleAudits()).containsKey("PLANNER");
            assertThat(result.report().roleOutcomeCounts()).containsKey("PLANNER");
            assertThat(calls).hasValue(5);
        } finally {
            orchestrator.shutdown();
        }
    }

    private static ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private static ToolCallback callback(String name, String result) {
        ToolCallback callback = mock(ToolCallback.class);
        ToolDefinition definition = mock(ToolDefinition.class);
        when(callback.getToolDefinition()).thenReturn(definition);
        when(callback.getToolMetadata()).thenReturn(ToolMetadata.builder().returnDirect(false).build());
        when(definition.name()).thenReturn(name);
        when(callback.call(any(String.class))).thenReturn(result);
        return callback;
    }
}
