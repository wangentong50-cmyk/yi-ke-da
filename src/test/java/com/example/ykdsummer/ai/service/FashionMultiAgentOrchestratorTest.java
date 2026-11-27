package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.ykdsummer.ai.model.ConversationMessage;
import com.example.ykdsummer.ai.memory.ConversationMemoryStore;
import com.example.ykdsummer.ai.orchestration.AgentExecutionBudget;
import com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder;
import com.example.ykdsummer.ai.orchestration.AgentExecutionModeContext;
import com.example.ykdsummer.ai.orchestration.AgentMemoryVersionContext;
import com.example.ykdsummer.ai.orchestration.AgentRunStore;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.orchestration.AgentTaskContract;
import com.example.ykdsummer.ai.orchestration.AgentToolCatalog;
import com.example.ykdsummer.ai.orchestration.AgentTurnContext;
import com.example.ykdsummer.ai.orchestration.AgentTurnContextHolder;
import com.example.ykdsummer.ai.orchestration.ToolRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

class FashionMultiAgentOrchestratorTest {

    @Test
    void parsesStructuredCandidateAndEvidenceReferencesForHandoff() {
        FashionMultiAgentOrchestrator.TaskResult result = FashionMultiAgentOrchestrator.TaskResult.success(
                "child-1", "root-1", AgentTaskContract.Role.RETRIEVER,
                """
                {"status":"SUCCESS","candidateRefs":[{"candidateId":"garment-7","assetVersion":2}],
                 "evidenceIds":["evidence-9"],"summary":"白色T恤"}
                """,
                List.of("search_wardrobe"), 3, new ObjectMapper());

        assertThat(result.status()).isEqualTo("SUCCESS");
        assertThat(result.candidateRefs()).containsExactly("garment-7@v2");
        assertThat(result.evidenceIds()).containsExactly("evidence-9");
        assertThat(result.warnings()).isEmpty();
    }

    @Test
    void classifiesStructuredToolErrorTextWithoutTreatingItAsEvidence() {
        assertThat(FashionMultiAgentOrchestrator.ToolOutcome.fromResponse(
                "search_conversation_history", "UNAVAILABLE：历史查询暂不可用。", 4))
                .extracting(FashionMultiAgentOrchestrator.ToolOutcome::status,
                        FashionMultiAgentOrchestrator.ToolOutcome::errorCode)
                .containsExactly(FashionMultiAgentOrchestrator.ToolOutcome.Status.FAILED,
                        "TOOL_UNAVAILABLE");
        assertThat(FashionMultiAgentOrchestrator.ToolOutcome.fromResponse(
                "search_wardrobe", "NO_EVIDENCE：没有找到足够证据。", 4))
                .extracting(FashionMultiAgentOrchestrator.ToolOutcome::status,
                        FashionMultiAgentOrchestrator.ToolOutcome::errorCode)
                .containsExactly(FashionMultiAgentOrchestrator.ToolOutcome.Status.EMPTY,
                        "NO_EVIDENCE");
    }

    @Test
    void validatesHandoffReferencesAgainstReadToolEvidence() {
        FashionMultiAgentOrchestrator.TaskResult result = FashionMultiAgentOrchestrator.TaskResult.success(
                "child-2", "root-1", AgentTaskContract.Role.RETRIEVER,
                """
                {"status":"SUCCESS",
                 "candidateRefs":[{"candidateId":"garment-7","assetVersion":2},
                                  {"candidateId":"hallucinated","assetVersion":1}],
                 "evidenceIds":["evidence-9","evidence-404"],"summary":"检索结果"}
                """,
                List.of("search_wardrobe"), 3, new ObjectMapper(),
                "[search_wardrobe] candidateId=garment-7 assetVersion=2 evidence-9");

        assertThat(result.status()).isEqualTo("SUCCESS");
        assertThat(result.candidateRefs()).containsExactly("garment-7@v2");
        assertThat(result.evidenceIds()).containsExactly("evidence-9");
        assertThat(result.warnings()).containsExactlyInAnyOrder(
                "candidate_refs_not_backed_by_tool_output",
                "evidence_ids_not_backed_by_tool_output");
    }

    @Test
    void doesNotTreatUnstructuredChildTextAsSuccessfulHandoff() {
        FashionMultiAgentOrchestrator.TaskResult result = FashionMultiAgentOrchestrator.TaskResult.success(
                "child-3", "root-1", AgentTaskContract.Role.RETRIEVER,
                "我觉得这件白T恤可以搭配牛仔裤", List.of(), 3, new ObjectMapper());

        assertThat(result.status()).isEqualTo("INVALID_OUTPUT");
        assertThat(result.warnings()).containsExactly("unstructured_handoff_output");
    }

    @Test
    void mapsCriticDecisionIntoStructuredHandoffStatus() {
        FashionMultiAgentOrchestrator.TaskResult result = FashionMultiAgentOrchestrator.TaskResult.success(
                "critic-1", "root-1", AgentTaskContract.Role.CRITIC,
                """
                {"decision":"PASS","candidateIndexes":[0],"issues":[],"warnings":[]}
                """, List.of(), 3, new ObjectMapper());

        assertThat(result.status()).isEqualTo("PASS");
        assertThat(result.warnings()).isEmpty();
    }

    @Test
    void rejectsCriticPayloadWhenQualityFieldsAreNotArrays() {
        FashionMultiAgentOrchestrator.TaskResult result = FashionMultiAgentOrchestrator.TaskResult.success(
                "critic-2", "root-1", AgentTaskContract.Role.CRITIC,
                """
                {"decision":"PASS","candidateIndexes":[0],"issues":"none","warnings":[]}
                """, List.of(), 3, new ObjectMapper());

        assertThat(result.status()).isEqualTo("INVALID_OUTPUT");
        assertThat(result.warnings()).contains("critic_issues_invalid");
    }

    @Test
    void rejectsCriticPayloadWithNegativeCandidateIndex() {
        FashionMultiAgentOrchestrator.TaskResult result = FashionMultiAgentOrchestrator.TaskResult.success(
                "critic-3", "root-1", AgentTaskContract.Role.CRITIC,
                """
                {"decision":"REVISE","candidateIndexes":[-1],"issues":[],"warnings":[]}
                """, List.of(), 3, new ObjectMapper());

        assertThat(result.status()).isEqualTo("INVALID_OUTPUT");
        assertThat(result.warnings()).contains("critic_candidate_indexes_invalid");
    }

    @Test
    void delegatesRetrievalInParallelThenRunsStylistAndCriticBeforeReturningContext() {
        ChatModel model = mock(ChatModel.class);
        AtomicInteger calls = new AtomicInteger();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> responseFor(calls.getAndIncrement()));
        ToolRegistry registry = mock(ToolRegistry.class);
        when(registry.allToolCallbacks()).thenReturn(List.of());
        ExecutorService workers = Executors.newFixedThreadPool(2);
        RecordingRunStore runStore = new RecordingRunStore();
        ConversationMemoryStore memory = mock(ConversationMemoryStore.class);
        when(memory.currentVersion("shadow-user"))
                .thenReturn(java.util.Optional.of(new ConversationMemoryStore.MemoryVersion(7, 3)));
        FashionMultiAgentOrchestrator orchestrator = new FashionMultiAgentOrchestrator(
                model, registry, null, new ObjectMapper(), workers, runStore,
                com.example.ykdsummer.ai.orchestration.AgentEvidenceValidator.noop(), memory);

        FashionIntentAnalyzer.Analysis analysis = new FashionIntentAnalyzer.Analysis(
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT,
                FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE,
                com.example.ykdsummer.fashion.domain.FashionRequestIntent.Entity.TOP,
                Set.of(), false, "", "CROSS_SOURCE");

        try (AgentExecutionBudgetHolder.Scope budget = AgentExecutionBudgetHolder.open(
                new AgentExecutionBudget(8, 4));
             AgentTurnContextHolder.Scope turn = AgentTurnContextHolder.open(
                     AgentTurnContext.create("user-1", "batch-1", 1, "test", null));
             AgentSessionContext.Scope session = AgentSessionContext.open(
                     new AgentSessionContext.Snapshot("user-1", "session-1", "搭配我的衣柜和外部参考"))) {
            var prepared = orchestrator.prepare(
                    "user-1", List.of(new ConversationMessage(
                            ConversationMessage.Role.USER, "搭配我的衣柜和外部参考")),
                    "搭配我的衣柜和外部参考",
                    analysis,
                    Set.of("search_wardrobe", "search_fashion_references"));

            assertThat(prepared).isPresent();
            assertThat(prepared.orElseThrow().tasks())
                    .extracting(FashionMultiAgentOrchestrator.TaskResult::role)
                    .containsExactly(
                            AgentTaskContract.Role.PLANNER,
                            AgentTaskContract.Role.RETRIEVER,
                            AgentTaskContract.Role.RETRIEVER,
                            AgentTaskContract.Role.STYLIST,
                            AgentTaskContract.Role.CRITIC);
            assertThat(prepared.orElseThrow().tasks())
                    .allSatisfy(task -> assertThat(task.taskId()).isNotBlank());
            assertThat(prepared.orElseThrow().promptContext())
                    .contains("WARDROBE_RETRIEVER", "REFERENCE_RETRIEVER", "STYLIST", "CRITIC");
            assertThat(calls).hasValue(5);
            assertThat(runStore.runs).hasSize(1);
            assertThat(runStore.steps).extracting(AgentRunStore.Step::role)
                    .contains("PLANNER", "RETRIEVER", "STYLIST", "CRITIC");
            assertThat(runStore.updates).last().isEqualTo("PREPARED:MAIN_AGENT");
        } finally {
            orchestrator.shutdown();
        }
    }

    @Test
    void shadowPreparationDoesNotWriteAgentRunLedger() {
        ChatModel model = mock(ChatModel.class);
        AtomicInteger calls = new AtomicInteger();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> responseFor(calls.getAndIncrement()));
        ToolRegistry registry = mock(ToolRegistry.class);
        when(registry.allToolCallbacks()).thenReturn(List.of());
        ExecutorService workers = Executors.newFixedThreadPool(2);
        RecordingRunStore runStore = new RecordingRunStore();
        FashionMultiAgentOrchestrator orchestrator = new FashionMultiAgentOrchestrator(
                model, registry, null, new ObjectMapper(), workers, runStore);
        FashionIntentAnalyzer.Analysis analysis = new FashionIntentAnalyzer.Analysis(
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT,
                FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE,
                com.example.ykdsummer.fashion.domain.FashionRequestIntent.Entity.TOP,
                Set.of(), false, "", "RECOMMEND_OUTFIT");

        try (AgentExecutionBudgetHolder.Scope budget = AgentExecutionBudgetHolder.open(
                new AgentExecutionBudget(8, 4));
             AgentExecutionModeContext.Scope shadow = AgentExecutionModeContext.openShadow()) {
            var prepared = orchestrator.prepare("shadow-user", List.of(), "结合衣柜和外部候选搭配",
                    analysis, Set.of("search_wardrobe", "search_fashion_references"));

            assertThat(prepared).isPresent();
            assertThat(runStore.runs).isEmpty();
            assertThat(runStore.steps).isEmpty();
            assertThat(runStore.updates).isEmpty();
            assertThat(runStore.usage).isEmpty();
            assertThat(prepared.orElseThrow().tasks())
                    .noneMatch(task -> "MEMORY_INVALIDATED".equals(task.status()));
        } finally {
            orchestrator.shutdown();
        }
    }

    @Test
    void ignoresUnknownPlannerRolesAndFallsBackToBackendSourcePolicy() {
        ChatModel model = mock(ChatModel.class);
        AtomicInteger calls = new AtomicInteger();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> switch (calls.getAndIncrement()) {
            case 0 -> response("""
                    {"roles":["DELETE_DATABASE","REFERENCE_RETRIEVER"],"reason":"bad"}
                    """);
            case 1 -> response("真实衣柜检索结果：candidate-1");
            case 2 -> response("搭配候选：candidate-1");
            default -> response("评审：PASS");
        });
        ToolRegistry registry = mock(ToolRegistry.class);
        when(registry.allToolCallbacks()).thenReturn(List.of());
        ExecutorService workers = Executors.newFixedThreadPool(2);
        FashionMultiAgentOrchestrator orchestrator = new FashionMultiAgentOrchestrator(
                model, registry, null, new ObjectMapper(), workers);
        FashionIntentAnalyzer.Analysis analysis = new FashionIntentAnalyzer.Analysis(
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT,
                FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE,
                com.example.ykdsummer.fashion.domain.FashionRequestIntent.Entity.TOP,
                Set.of(), false, "", "RECOMMEND_OUTFIT");

        try (AgentExecutionBudgetHolder.Scope budget = AgentExecutionBudgetHolder.open(
                new AgentExecutionBudget(8, 4))) {
            var prepared = orchestrator.prepare("user-1", List.of(), "用我的衣柜搭配",
                    analysis, Set.of("search_wardrobe"));

            assertThat(prepared).isPresent();
            assertThat(prepared.orElseThrow().tasks())
                    .extracting(FashionMultiAgentOrchestrator.TaskResult::role)
                    .contains(AgentTaskContract.Role.RETRIEVER, AgentTaskContract.Role.STYLIST);
            assertThat(prepared.orElseThrow().plannerFallback()).isTrue();
            assertThat(prepared.orElseThrow().promptContext()).doesNotContain("DELETE_DATABASE");
        } finally {
            orchestrator.shutdown();
        }
    }

    @Test
    void givesRetrieversOnlyReadOnlyCallbacksAndKeepsWriteCallbacksOut() {
        ChatModel model = mock(ChatModel.class);
        AtomicInteger calls = new AtomicInteger();
        List<Prompt> prompts = new CopyOnWriteArrayList<>();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            prompts.add(invocation.getArgument(0));
            return responseFor(calls.getAndIncrement());
        });
        ToolRegistry registry = mock(ToolRegistry.class);
        List<ToolCallback> registeredCallbacks = List.of(
                callback("search_wardrobe"), callback("search_fashion_references"),
                callback("search_conversation_history"), callback("read_conversation_excerpt"),
                callback("add_wardrobe_item"));
        when(registry.allToolCallbacks()).thenReturn(registeredCallbacks);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        FashionMultiAgentOrchestrator orchestrator = new FashionMultiAgentOrchestrator(
                model, registry, null, new ObjectMapper(), workers);
        FashionIntentAnalyzer.Analysis analysis = new FashionIntentAnalyzer.Analysis(
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT,
                FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE,
                com.example.ykdsummer.fashion.domain.FashionRequestIntent.Entity.TOP,
                Set.of(), false, "", "RECOMMEND_OUTFIT");

        try (AgentExecutionBudgetHolder.Scope budget = AgentExecutionBudgetHolder.open(
                new AgentExecutionBudget(8, 4))) {
            assertThat(orchestrator.prepare("user-1", List.of(), "搭配我的衣柜和外部参考",
                    analysis, Set.of("search_wardrobe", "search_fashion_references",
                            "search_conversation_history", "read_conversation_excerpt", "add_wardrobe_item")))
                    .isPresent();
        } finally {
            orchestrator.shutdown();
        }

        List<String> childCallbackNames = prompts.stream()
                .map(Prompt::getOptions)
                .filter(ToolCallingChatOptions.class::isInstance)
                .map(ToolCallingChatOptions.class::cast)
                .flatMap(options -> options.getToolCallbacks().stream())
                .map(callback -> callback.getToolDefinition().name())
                .toList();
        assertThat(childCallbackNames)
                .contains("search_wardrobe", "search_fashion_references",
                        "search_conversation_history", "read_conversation_excerpt")
                .doesNotContain("add_wardrobe_item");
    }

    @Test
    void doesNotStartDelegationWhenIntentStillNeedsClarification() {
        ChatModel model = mock(ChatModel.class);
        ToolRegistry registry = mock(ToolRegistry.class);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        FashionMultiAgentOrchestrator orchestrator = new FashionMultiAgentOrchestrator(
                model, registry, null, new ObjectMapper(), workers);
        FashionIntentAnalyzer.Analysis analysis = new FashionIntentAnalyzer.Analysis(
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT,
                FashionIntentAnalyzer.SourcePolicy.UNSPECIFIED,
                com.example.ykdsummer.fashion.domain.FashionRequestIntent.Entity.TOP,
                Set.of("sourcePolicy"), true, "优先从衣柜还是外部找？",
                "LLM_CLARIFICATION");

        try {
            assertThat(orchestrator.prepare("user-1", List.of(), "帮我搭配一下",
                    analysis, Set.of("search_wardrobe"))).isEmpty();
            verify(model, org.mockito.Mockito.never()).call(any(Prompt.class));
        } finally {
            orchestrator.shutdown();
        }
    }

    @Test
    void skipsChildCriticWhenRecommendationServiceOwnsTheSemanticReview() {
        ChatModel model = mock(ChatModel.class);
        AtomicInteger calls = new AtomicInteger();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> responseFor(calls.getAndIncrement()));
        ToolRegistry registry = mock(ToolRegistry.class);
        when(registry.allToolCallbacks()).thenReturn(List.of());
        ExecutorService workers = Executors.newFixedThreadPool(2);
        FashionMultiAgentOrchestrator orchestrator = new FashionMultiAgentOrchestrator(
                model, registry, null, new ObjectMapper(), workers);
        orchestrator.setAuthoritativeSoftCriticEnabled(true);
        FashionIntentAnalyzer.Analysis analysis = new FashionIntentAnalyzer.Analysis(
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT,
                FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE,
                com.example.ykdsummer.fashion.domain.FashionRequestIntent.Entity.TOP,
                Set.of(), false, "", "RECOMMEND_OUTFIT");

        try (AgentExecutionBudgetHolder.Scope budget = AgentExecutionBudgetHolder.open(
                new AgentExecutionBudget(8, 4))) {
            var prepared = orchestrator.prepare("user-1", List.of(), "搭配我的衣柜和外部参考",
                    analysis, Set.of("search_wardrobe", "search_fashion_references"));
            assertThat(prepared).isPresent();
            assertThat(prepared.orElseThrow().tasks())
                    .extracting(FashionMultiAgentOrchestrator.TaskResult::role)
                    .doesNotContain(AgentTaskContract.Role.CRITIC);
            assertThat(calls).hasValue(4);
        } finally {
            orchestrator.shutdown();
        }
    }

    @Test
    void stopsChildrenWhenAuthoritativeMemoryVersionChanges() {
        ChatModel model = mock(ChatModel.class);
        when(model.call(any(Prompt.class))).thenReturn(response(
                "{\"roles\":[\"WARDROBE_RETRIEVER\",\"STYLIST\"]}"));
        ToolRegistry registry = mock(ToolRegistry.class);
        when(registry.allToolCallbacks()).thenReturn(List.of());
        ConversationMemoryStore memory = mock(ConversationMemoryStore.class);
        when(memory.currentVersion("user-1"))
                .thenReturn(java.util.Optional.of(new ConversationMemoryStore.MemoryVersion(7, 3)));
        ExecutorService workers = Executors.newFixedThreadPool(2);
        FashionMultiAgentOrchestrator orchestrator = new FashionMultiAgentOrchestrator(
                model, registry, null, new ObjectMapper(), workers,
                AgentRunStore.noop(), com.example.ykdsummer.ai.orchestration.AgentEvidenceValidator.noop(), memory);
        FashionIntentAnalyzer.Analysis analysis = new FashionIntentAnalyzer.Analysis(
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT,
                FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE,
                com.example.ykdsummer.fashion.domain.FashionRequestIntent.Entity.TOP,
                Set.of(), false, "", "RECOMMEND_OUTFIT");

        try (AgentMemoryVersionContext.Scope version = AgentMemoryVersionContext.open("user-1", 0, 0)) {
            var prepared = orchestrator.prepare("user-1", List.of(), "用我的衣柜搭配",
                    analysis, Set.of("search_wardrobe"));

            assertThat(prepared).isPresent();
            assertThat(prepared.orElseThrow().tasks())
                    .anyMatch(task -> "MEMORY_INVALIDATED".equals(task.status()));
            assertThat(prepared.orElseThrow().promptContext())
                    .contains("MEMORY_INVALIDATED", "共享记忆版本已变化");
        } finally {
            orchestrator.shutdown();
        }
    }

    @Test
    void discardsCompletedChildOutputWhenMemoryChangesBeforeRootHandoff() {
        ChatModel model = mock(ChatModel.class);
        AtomicInteger calls = new AtomicInteger();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> switch (calls.getAndIncrement()) {
            case 0 -> response("{\"roles\":[\"WARDROBE_RETRIEVER\",\"STYLIST\"]}");
            default -> response("{\"status\":\"SUCCESS\",\"candidateRefs\":[{\"candidateId\":\"candidate-old\",\"assetVersion\":1}],\"evidenceIds\":[\"evidence-old\"],\"summary\":\"old result\"}");
        });
        ToolRegistry registry = mock(ToolRegistry.class);
        when(registry.allToolCallbacks()).thenReturn(List.of());
        ConversationMemoryStore memory = mock(ConversationMemoryStore.class);
        AtomicInteger versionReads = new AtomicInteger();
        when(memory.currentVersion("user-1")).thenAnswer(invocation ->
                versionReads.incrementAndGet() <= 3
                        ? java.util.Optional.of(new ConversationMemoryStore.MemoryVersion(0, 0))
                        : java.util.Optional.of(new ConversationMemoryStore.MemoryVersion(1, 0)));
        ExecutorService workers = Executors.newFixedThreadPool(1);
        FashionMultiAgentOrchestrator orchestrator = new FashionMultiAgentOrchestrator(
                model, registry, null, new ObjectMapper(), workers,
                AgentRunStore.noop(), com.example.ykdsummer.ai.orchestration.AgentEvidenceValidator.noop(), memory);
        FashionIntentAnalyzer.Analysis analysis = new FashionIntentAnalyzer.Analysis(
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT,
                FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE,
                com.example.ykdsummer.fashion.domain.FashionRequestIntent.Entity.TOP,
                Set.of(), false, "", "RECOMMEND_OUTFIT");

        try {
            var prepared = orchestrator.prepare("user-1", List.of(), "用我的衣柜搭配",
                    analysis, Set.of("search_wardrobe"));

            assertThat(prepared).isPresent();
            var value = prepared.orElseThrow();
            assertThat(value.status()).isEqualTo(FashionMultiAgentOrchestrator.PreparedContext.Status.MEMORY_INVALIDATED);
            assertThat(value.promptContext()).contains("MEMORY_INVALIDATED");
            assertThat(value.promptContext()).doesNotContain("candidate-old", "evidence-old", "old result");
            assertThat(calls).hasValue(2);
        } finally {
            orchestrator.shutdown();
        }
    }

    @Test
    void recordsProviderReportedUsageWithoutInventingUnknownUsage() {
        ChatModel model = mock(ChatModel.class);
        AtomicInteger calls = new AtomicInteger();
        when(model.call(any(Prompt.class))).thenAnswer(invocation ->
                responseWithUsage(calls.getAndIncrement() == 0
                        ? "{\"roles\":[\"WARDROBE_RETRIEVER\",\"STYLIST\"]}"
                        : "{\"status\":\"SUCCESS\",\"summary\":\"ok\"}", 10, 4));
        ToolRegistry registry = mock(ToolRegistry.class);
        when(registry.allToolCallbacks()).thenReturn(List.of());
        ExecutorService workers = Executors.newFixedThreadPool(2);
        RecordingRunStore runStore = new RecordingRunStore();
        FashionMultiAgentOrchestrator orchestrator = new FashionMultiAgentOrchestrator(
                model, registry, null, new ObjectMapper(), workers, runStore);
        FashionIntentAnalyzer.Analysis analysis = new FashionIntentAnalyzer.Analysis(
                FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT,
                FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE,
                com.example.ykdsummer.fashion.domain.FashionRequestIntent.Entity.TOP,
                Set.of(), false, "", "RECOMMEND_OUTFIT");

        try (AgentExecutionBudgetHolder.Scope budget = AgentExecutionBudgetHolder.open(
                new AgentExecutionBudget(8, 4))) {
            assertThat(orchestrator.prepare("user-1", List.of(), "用我的衣柜搭配",
                    analysis, Set.of("search_wardrobe"))).isPresent();
            assertThat(runStore.steps).anyMatch(AgentRunStore.Step::usageReported);
            assertThat(runStore.steps.stream().filter(AgentRunStore.Step::usageReported)
                    .map(AgentRunStore.Step::totalTokens).toList()).isNotEmpty();
            assertThat(runStore.usage).hasSize(3).allMatch(value -> value.equals("10/4/14"));
        } finally {
            orchestrator.shutdown();
        }
    }

    private static ChatResponse responseFor(int call) {
        return switch (call) {
            case 0 -> response("""
                    {"roles":["WARDROBE_RETRIEVER","REFERENCE_RETRIEVER","STYLIST","CRITIC"],"reason":"cross"}
                    """);
            case 1, 2 -> response("真实检索结果：candidate-1，白色上衣，version=2，evidence=ref-1");
            case 3 -> response("""
                    {"status":"SUCCESS","candidates":[{"id":"candidate-1","role":"TOP"}],"summary":"适合通勤"}
                    """);
            default -> response("""
                    {"decision":"PASS","candidateIndexes":[],"issues":[],"warnings":[]}
                    """);
        };
    }

    private static ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private static ChatResponse responseWithUsage(String text, int promptTokens, int completionTokens) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))),
                ChatResponseMetadata.builder()
                        .usage(new DefaultUsage(promptTokens, completionTokens, promptTokens + completionTokens))
                        .build());
    }

    private static ToolCallback callback(String name) {
        ToolCallback callback = mock(ToolCallback.class);
        ToolDefinition definition = mock(ToolDefinition.class);
        when(callback.getToolDefinition()).thenReturn(definition);
        when(callback.getToolMetadata()).thenReturn(ToolMetadata.builder().returnDirect(false).build());
        when(definition.name()).thenReturn(name);
        return callback;
    }

    private static final class RecordingRunStore implements AgentRunStore {
        private final List<Run> runs = new CopyOnWriteArrayList<>();
        private final List<Step> steps = new CopyOnWriteArrayList<>();
        private final List<String> updates = new CopyOnWriteArrayList<>();
        private final List<String> usage = new CopyOnWriteArrayList<>();

        @Override
        public void start(Run run) {
            runs.add(run);
        }

        @Override
        public void step(Step step) {
            steps.add(step);
        }

        @Override
        public void update(String runId, String userId, String status, String stage) {
            updates.add(status + ":" + stage);
        }

        @Override
        public void recordUsage(String runId, String userId, long promptTokens, long completionTokens,
                long totalTokens, boolean reported) {
            if (reported) usage.add(promptTokens + "/" + completionTokens + "/" + totalTokens);
        }

        @Override
        public java.util.Optional<Run> find(String userId, String runId) {
            return runs.stream().filter(run -> run.runId().equals(runId)).findFirst();
        }
    }
}
