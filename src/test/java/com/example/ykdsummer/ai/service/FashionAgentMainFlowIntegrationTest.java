package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.ykdsummer.ai.memory.ConversationContextService;
import com.example.ykdsummer.ai.memory.ConversationMemoryProperties;
import com.example.ykdsummer.ai.memory.ConversationMemoryStore;
import com.example.ykdsummer.ai.model.ConversationMessage;
import com.example.ykdsummer.ai.orchestration.AgentExecutionBudget;
import com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder;
import com.example.ykdsummer.ai.orchestration.AgentEvidenceValidator;
import com.example.ykdsummer.ai.orchestration.AgentRunStore;
import com.example.ykdsummer.ai.orchestration.ToolRegistry;
import com.example.ykdsummer.fashion.application.FashionCoreService;
import com.example.ykdsummer.fashion.application.FashionReferenceSemanticSearchService;
import com.example.ykdsummer.fashion.application.FashionVisionCandidateAnalyzer;
import com.example.ykdsummer.fashion.application.FashionWardrobeIngestionService;
import com.example.ykdsummer.fashion.application.GarmentCutoutService;
import com.example.ykdsummer.fashion.application.OutfitRecommendationEngine;
import com.example.ykdsummer.fashion.application.OutfitRecommendationService;
import com.example.ykdsummer.fashion.application.WardrobeConfirmationRecovery;
import com.example.ykdsummer.fashion.config.OutfitRecommendationProperties;
import com.example.ykdsummer.fashion.domain.ClothingCandidate;
import com.example.ykdsummer.fashion.domain.ClothingCandidateStatus;
import com.example.ykdsummer.fashion.domain.ClothingCompletenessStatus;
import com.example.ykdsummer.fashion.domain.FashionImageAsset;
import com.example.ykdsummer.fashion.domain.GarmentDraftVersion;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationRequest;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationResult;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.domain.WardrobeConfirmationOperation;
import com.example.ykdsummer.fashion.persistence.FashionWardrobeIngestionRepository;
import com.example.ykdsummer.fashion.persistence.FashionWardrobeOperationRepository;
import com.example.ykdsummer.fashion.persistence.OutfitRecommendationRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * Offline seam for the main learning flow. It uses the real route/intent layer,
 * real child orchestrator, real recommendation application service and real
 * confirmation idempotency service; model and persistence ports are local fakes.
 */
class FashionAgentMainFlowIntegrationTest {

    @Test
    void runsRecommendationThenReceiptFirstWardrobeConfirmationWithoutDuplicateWrite() {
        String userId = "flow-user";
        String prompt = "用我的衣柜搭配一套通勤穿搭";
        ConversationMemoryStore memoryStore = mock(ConversationMemoryStore.class);
        ConversationMemoryStore.Turn turn = new ConversationMemoryStore.Turn(7L, 0L, 31L, "flow-turn");
        when(memoryStore.begin(eq(userId), anyString(), eq(prompt))).thenReturn(turn);
        when(memoryStore.snapshot(eq(userId), eq(turn), anyInt())).thenReturn(
                new ConversationMemoryStore.Snapshot(
                        7L, 0L, 0L, null,
                        List.of(new ConversationMemoryStore.Message(
                                30L, "previous-turn", ConversationMessage.Role.USER,
                                "我喜欢简约通勤风", Instant.now(), "COMPLETE")), false));
        when(memoryStore.preferences(userId)).thenReturn("STYLE:SIMPLE:POSITIVE");
        ConversationContextService memory = new ConversationContextService(
                memoryStore, new ConversationMemoryProperties(),
                (user, previous, prefix) -> Optional.empty());
        memory.open(userId, prompt);
        var preparedMemory = memory.prepare(userId, prompt);
        assertThat(preparedMemory.history()).extracting(ConversationMessage::text)
                .containsExactly("我喜欢简约通勤风");
        assertThat(preparedMemory.context()).contains("STYLE:SIMPLE:POSITIVE");
        memory.complete(userId, "本地演示上下文已加载", true);
        memory.close();

        Set<String> availableTools = Set.of("search_wardrobe", "recommend_outfits_from_wardrobe");
        var routePlan = new LlmToolRoutePlanner.Plan(
                LlmToolRoutePlanner.Decision.ROUTE,
                List.of("recommend_outfits_from_wardrobe"),
                "",
                "RECOMMEND_OUTFIT",
                "RECOMMEND_PERSONAL",
                Set.of(com.example.ykdsummer.ai.orchestration.AgentToolCatalog.CapabilityPackage.WARDROBE_SEARCH),
                List.of(),
                "PERSONAL_WARDROBE",
                "UNSPECIFIED",
                LlmToolRoutePlanner.Constraints.empty(),
                List.of(new LlmToolRoutePlanner.Step(
                        "recommend", "RECOMMEND_OUTFIT", "recommend_outfits_from_wardrobe", List.of())),
                false,
                1.0);
        var analysis = FashionIntentAnalyzer.analyze(routePlan);
        assertThat(analysis.intent()).isEqualTo(FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT);
        assertThat(analysis.sourcePolicy()).isEqualTo(FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE);

        ChatModel model = mock(ChatModel.class);
        AtomicInteger modelCalls = new AtomicInteger();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> switch (modelCalls.getAndIncrement()) {
            case 0 -> response("{\"roles\":[\"WARDROBE_RETRIEVER\",\"STYLIST\"]}");
            case 1 -> response("{\"status\":\"SUCCESS\",\"candidateRefs\":[{\"candidateId\":\"wardrobe-top\",\"assetVersion\":2}],\"evidenceIds\":[\"wardrobe-evidence\"],\"summary\":\"白色T恤可用于通勤\"}");
            default -> response("{\"status\":\"SUCCESS\",\"candidateRefs\":[\"wardrobe-top\"],\"evidenceIds\":[\"wardrobe-evidence\"],\"summary\":\"白色T恤搭配深色长裤\"}");
        });
        ToolRegistry tools = mock(ToolRegistry.class);
        when(tools.allToolCallbacks()).thenReturn(List.of());
        ExecutorService workers = Executors.newFixedThreadPool(1);
        FashionMultiAgentOrchestrator orchestrator = new FashionMultiAgentOrchestrator(
                model, tools, null, new ObjectMapper(), workers,
                AgentRunStore.noop(), AgentEvidenceValidator.noop(), null);

        WardrobeItem top = wardrobe(101L, "白色小猫T恤", "T_SHIRT", "WHITE");
        WardrobeItem bottom = wardrobe(102L, "深蓝直筒裤", "STRAIGHT_PANTS", "NAVY");
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        OutfitRecommendationService recommendations = recommendationService(wardrobe, top, bottom);
        OutfitRecommendationResult recommendation;

        ClothingCandidate candidate = candidate();
        WardrobeItem confirmed = wardrobe(201L, "白色小猫T恤", "T_SHIRT", "WHITE");
        FashionWardrobeIngestionService confirmation = confirmationService(candidate, confirmed, wardrobe);

        try (AgentExecutionBudgetHolder.Scope budget = AgentExecutionBudgetHolder.open(
                new AgentExecutionBudget(8, 4))) {
            var prepared = orchestrator.prepare(userId,
                    preparedMemory.history(),
                    prompt, analysis, availableTools);
            assertThat(prepared).isPresent();
            assertThat(prepared.orElseThrow().status())
                    .isEqualTo(FashionMultiAgentOrchestrator.PreparedContext.Status.READY);
            assertThat(prepared.orElseThrow().tasks())
                    .extracting(FashionMultiAgentOrchestrator.TaskResult::role)
                    .contains(
                            com.example.ykdsummer.ai.orchestration.AgentTaskContract.Role.RETRIEVER,
                            com.example.ykdsummer.ai.orchestration.AgentTaskContract.Role.STYLIST);

            recommendation = recommendations.recommend(new OutfitRecommendationRequest(
                    userId, top.id(), List.of("通勤"), List.of("SUMMER"),
                    "晴天 28°C", List.of("简约"), "明天", 1));
        } finally {
            orchestrator.shutdown();
        }

        assertThat(recommendation.options()).hasSize(1);
        assertThat(recommendation.options().getFirst().items())
                .extracting(OutfitRecommendationResult.Item::wardrobeItemId)
                .containsExactly(top.id(), bottom.id());

        try (var request = com.example.ykdsummer.fashion.application.WardrobeConfirmationRequest.open(userId)) {
            assertThatThrownBy(() -> {
                confirmation.confirmCandidate(userId, candidate.id(), 2);
                // The transaction has committed, but the response is lost at the caller boundary.
                throw new AiGatewayException(AiGatewayException.Kind.TEMPORARY_UNAVAILABLE);
            }).isInstanceOf(AiGatewayException.class);
        }
        try (var retry = com.example.ykdsummer.fashion.application.WardrobeConfirmationRequest.open(userId)) {
            WardrobeItem replay = confirmation.confirmCandidate(userId, candidate.id(), 2);
            assertThat(replay.id()).isEqualTo(confirmed.id());
        }
        verify(wardrobe, times(1)).addWardrobeItemWithImage(eq(userId), any(), eq("cutout-v2"), eq(2));

        // Simulate a response timeout after commit: the retry path only reads
        // the durable operation receipt and never invokes the wardrobe write again.
        String operationId = com.example.ykdsummer.fashion.application.WardrobeConfirmationOperationIds
                .forCandidate(userId, candidate.id());
        FashionWardrobeOperationRepository recoveryOperations = mock(FashionWardrobeOperationRepository.class);
        when(recoveryOperations.findByOperationId(eq(userId), eq(operationId))).thenReturn(Optional.of(
                new WardrobeConfirmationOperation(operationId, candidate.appUserId(), candidate.instanceId(),
                        candidate.id(), 2, 601L, confirmed.id(), "白色小猫T恤第2版", Instant.now(), Instant.now())));
        WardrobeConfirmationRecovery recovery = new WardrobeConfirmationRecovery(recoveryOperations);
        try (var timeoutTurn = com.example.ykdsummer.fashion.application.WardrobeConfirmationRequest.open(userId)) {
            com.example.ykdsummer.fashion.application.WardrobeConfirmationRequest.record(
                    userId, candidate.id(), 2);
            assertThat(recovery.recover(userId, false)).hasValueSatisfying(reply ->
                    assertThat(reply).contains("已确认入库成功", "第2版"));
        }
        verify(recoveryOperations).findByOperationId(userId, operationId);
    }

    private static OutfitRecommendationService recommendationService(
            FashionCoreService wardrobe, WardrobeItem top, WardrobeItem bottom
    ) {
        FashionReferenceSemanticSearchService publicSearch = mock(FashionReferenceSemanticSearchService.class);
        OutfitRecommendationEngine engine = mock(OutfitRecommendationEngine.class);
        OutfitRecommendationRepository repository = mock(OutfitRecommendationRepository.class);
        var critic = mock(com.example.ykdsummer.fashion.application.OutfitRecommendationCritic.class);
        OutfitRecommendationService service = new OutfitRecommendationService(
                wardrobe, publicSearch, engine, critic, repository, new OutfitRecommendationProperties());
        OutfitRecommendationRequest request = new OutfitRecommendationRequest(
                "flow-user", top.id(), List.of("通勤"), List.of("SUMMER"),
                "晴天 28°C", List.of("简约"), "明天", 1);
        when(wardrobe.ownedWardrobeItem("flow-user", top.id())).thenReturn(Optional.of(top));
        when(wardrobe.activeWardrobeItems("flow-user", 1000)).thenReturn(List.of(top, bottom));
        when(wardrobe.primaryWardrobeImages("flow-user", List.of(top.id(), bottom.id())))
                .thenReturn(Map.of(top.id(), new FashionImageAsset(501L, "top", 1, "image/png"),
                        bottom.id(), new FashionImageAsset(502L, "bottom", 1, "image/png")));
        when(wardrobe.preferences("flow-user")).thenReturn(List.of());
        when(publicSearch.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of());
        when(repository.recentlyRecommendedItemIds("flow-user", 60)).thenReturn(Set.of());
        when(engine.recommend(any(), any(), any(), any(), any(), any())).thenReturn(
                new OutfitRecommendationEngine.EngineResult(List.of(new OutfitRecommendationEngine.Candidate(
                        Map.of("TOP", top, "BOTTOM", bottom), 91d, Map.of("style", .9d),
                        List.of(new OutfitRecommendationResult.Evidence(1L, "look-1", "BOTTOM", "深色下装", .9d)))), null));
        when(critic.review(any())).thenReturn(new com.example.ykdsummer.fashion.application.OutfitRecommendationCriticReview(List.of(), List.of()));
        when(repository.save(eq(request), any())).thenAnswer(invocation -> invocation.getArgument(1));
        return service;
    }

    private static FashionWardrobeIngestionService confirmationService(
            ClothingCandidate candidate, WardrobeItem confirmed, FashionCoreService fashion
    ) {
        FashionWardrobeIngestionRepository repository = mock(FashionWardrobeIngestionRepository.class);
        FashionWardrobeOperationRepository operations = mock(FashionWardrobeOperationRepository.class);
        FashionImageAsset cutout = new FashionImageAsset(601L, "cutout-v2", 2, "image/png");
        FashionImageAsset original = new FashionImageAsset(11L, "original", 1, "image/jpeg");
        GarmentDraftVersion version = new GarmentDraftVersion(2, "cutout-task", "加长", cutout, Instant.now(), true);
        String operationId = com.example.ykdsummer.fashion.application.WardrobeConfirmationOperationIds
                .forCandidate("flow-user", candidate.id());
        WardrobeConfirmationOperation receipt = new WardrobeConfirmationOperation(
                operationId, candidate.appUserId(), candidate.instanceId(), candidate.id(), 2,
                cutout.assetVersionId(), confirmed.id(), "白色小猫T恤第2版", Instant.now(), Instant.now());
        when(operations.findByOperationId(eq("flow-user"), eq(operationId)))
                .thenReturn(Optional.empty(), Optional.of(receipt));
        when(operations.findByCandidateForUpdate("flow-user", candidate.id())).thenReturn(Optional.empty());
        when(repository.candidateForUpdate("flow-user", candidate.id())).thenReturn(Optional.of(candidate));
        when(repository.draftVersions("flow-user", candidate.id())).thenReturn(List.of(version));
        when(repository.requireOwnedImageVersion("flow-user", cutout.assetVersionId())).thenReturn(cutout);
        when(repository.requireOwnedImageVersion("flow-user", original.assetVersionId())).thenReturn(original);
        when(fashion.addWardrobeItemWithImage(eq("flow-user"), any(), eq(cutout.assetId()), eq(cutout.version())))
                .thenReturn(confirmed);
        when(fashion.ownedWardrobeItem("flow-user", confirmed.id())).thenReturn(Optional.of(confirmed));
        return serviceWithAttempts(repository, operations, fashion);
    }

    private static FashionWardrobeIngestionService serviceWithAttempts(
            FashionWardrobeIngestionRepository repository,
            FashionWardrobeOperationRepository operations,
            FashionCoreService fashion
    ) {
        FashionWardrobeIngestionService service = new FashionWardrobeIngestionService(
                repository, operations, fashion, mock(FashionVisionCandidateAnalyzer.class),
                mock(GarmentCutoutService.class), mock(LocalImageAssetStore.class), new ObjectMapper());
        return service;
    }

    private static ClothingCandidate candidate() {
        Instant now = Instant.now();
        return new ClothingCandidate("wardrobe-top", 1L, "instance-1", 11L, 0,
                "白色小猫T恤", "T_SHIRT", "WHITE", List.of(), List.of("简约"), "REGULAR",
                List.of("SUMMER"), "{}", BigDecimal.ONE, BigDecimal.ONE,
                ClothingCompletenessStatus.READY, "", ClothingCandidateStatus.AWAITING_FINAL_CONFIRMATION,
                601L, null, "offline", "fake", "v1", now.plusSeconds(300), now, now);
    }

    private static WardrobeItem wardrobe(long id, String name, String category, String color) {
        Instant now = Instant.now();
        return new WardrobeItem(id, 1L, "instance-1", category, color,
                List.of(), List.of("简约"), "REGULAR", "SOLID", List.of("SUMMER"),
                List.of("通勤"), "COTTON", "ACTIVE", "COMPLETE", 1, BigDecimal.ONE,
                "USER", "", now, now);
    }

    private static ChatResponse response(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }
}
