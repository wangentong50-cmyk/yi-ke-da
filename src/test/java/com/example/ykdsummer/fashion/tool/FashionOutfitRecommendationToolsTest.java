package com.example.ykdsummer.fashion.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.OutfitRecommendationService;
import com.example.ykdsummer.fashion.application.FashionRecommendationActionStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitService;
import com.example.ykdsummer.fashion.config.OutfitRecommendationProperties;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationRequest;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationResult;
import com.example.ykdsummer.fashion.domain.OutfitRenderStatus;
import com.example.ykdsummer.fashion.persistence.OutfitRecommendationRepository;
import java.time.Instant;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

class FashionOutfitRecommendationToolsTest {

    @Test
    void injectsCurrentUserAndReturnsNaturalRankedOptionsWithoutInternalIds() {
        OutfitRecommendationService service = mock(OutfitRecommendationService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("managed:instance-a:wechat-user");
        FashionOutfitRecommendationTools tools = new FashionOutfitRecommendationTools(
                service, collector, AiTraceLogger.disabled());
        when(service.recommend(any())).thenReturn(result());

        String output = callback(tools).call("""
                {"wardrobeItemId":42,"occasionTags":["通勤"],"seasonTags":["夏季"],
                 "weatherSummary":"武汉 30°C 晴","styleTags":["简约"],"targetTime":"明天上午","limit":3}
                """);

        assertThat(output)
                .contains("我从你的衣柜里找到", "第 1 套", "白色短袖 + 深蓝直筒裤", "图片暂时还没准备好")
                .doesNotContain("internal-option", "wardrobeItemId", "42", "89.4", "reference-1",
                        "公共 Look", "后台处理");
        ArgumentCaptor<OutfitRecommendationRequest> request =
                ArgumentCaptor.forClass(OutfitRecommendationRequest.class);
        verify(service).recommend(request.capture());
        assertThat(request.getValue().externalUserId()).isEqualTo("managed:instance-a:wechat-user");
        assertThat(request.getValue().anchorWardrobeItemId()).isEqualTo(42L);
        assertThat(request.getValue().occasionTags()).containsExactly("通勤");
        assertThat(request.getValue().maxResults()).isEqualTo(3);
        assertThat(collector.finishSnapshot().evidence())
                .anyMatch(value -> value.toolName().equals("recommend_outfits_from_wardrobe")
                        && value.provesTask() && value.count() == 1)
                .anyMatch(value -> value.toolName().equals("recommend_outfits_from_wardrobe")
                        && value.provesRetrieval() && value.count() == 1);
    }

    @Test
    void explainsEvidenceBoundMissingItemWithoutInventingAnOutfit() {
        OutfitRecommendationService service = mock(OutfitRecommendationService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("wechat-user");
        FashionOutfitRecommendationTools tools = new FashionOutfitRecommendationTools(
                service, collector, AiTraceLogger.disabled());
        when(service.recommend(any())).thenReturn(new OutfitRecommendationResult(
                "run-internal", 42L, List.of(),
                new OutfitRecommendationResult.MissingItem("BOTTOM",
                        "衣橱里暂时缺少适合这件衣服的深色直筒裤", 4, 0.8d), Instant.now()));

        String output = callback(tools).call("{\"wardrobeItemId\":42}");

        assertThat(output).contains("深色直筒裤", "搭配证据")
                .doesNotContain("run-internal", "BOTTOM", "42");
        assertThat(collector.finishSnapshot().evidence())
                .anyMatch(value -> value.toolName().equals("recommend_outfits_from_wardrobe")
                        && value.provesRetrieval() && value.count() == 0);
    }

    @Test
    void allowsAWholeWardrobeRequestWithoutAnAnchorItem() {
        OutfitRecommendationService service = mock(OutfitRecommendationService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("whole-wardrobe-user");
        FashionOutfitRecommendationTools tools = new FashionOutfitRecommendationTools(
                service, collector, AiTraceLogger.disabled());
        when(service.recommend(any())).thenReturn(result());

        callback(tools).call("{\"occasionTags\":[\"出游\"],\"seasonTags\":[\"夏季\"]}");

        ArgumentCaptor<OutfitRecommendationRequest> request =
                ArgumentCaptor.forClass(OutfitRecommendationRequest.class);
        verify(service).recommend(request.capture());
        assertThat(request.getValue().anchorWardrobeItemId()).isZero();
        collector.finish();
    }

    @Test
    void passesInheritedNaturalLanguageExclusionIntoRecommendationRequest() {
        OutfitRecommendationService service = mock(OutfitRecommendationService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("constraint-user");
        FashionOutfitRecommendationTools tools = new FashionOutfitRecommendationTools(
                service, collector, AiTraceLogger.disabled());
        when(service.recommend(any())).thenReturn(result());

        AgentSessionContext.set("constraint-user", "session", "不用问了，按春秋来选");
        AgentSessionContext.setPolicyRequest("不用问了\n[内部临时搭配约束：excludeTopColors=WHITE；]");
        try {
            callback(tools).call("{\"limit\":3}");
        } finally {
            AgentSessionContext.clear();
            collector.finish();
        }

        ArgumentCaptor<OutfitRecommendationRequest> request =
                ArgumentCaptor.forClass(OutfitRecommendationRequest.class);
        verify(service).recommend(request.capture());
        assertThat(request.getValue().constraints().excludedTopColors()).containsExactly("WHITE");
    }

    @Test
    void locksASelectedRankThroughTheServerSideActionStore() {
        OutfitRecommendationService service = mock(OutfitRecommendationService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("selection-user");
        FashionRecommendationActionStore actions = new FashionRecommendationActionStore();
        FashionOutfitRecommendationTools tools = new FashionOutfitRecommendationTools(
                service, collector, AiTraceLogger.disabled(), actions);
        when(service.recommend(any())).thenReturn(result());

        callback(tools, "recommend_outfits_from_wardrobe").call("{}");
        String output = callback(tools, "select_recommended_outfit").call("{\"optionRank\":1}");

        assertThat(output).contains("已锁定第 1 套", "真实衣橱单品")
                .doesNotContain("internal-option", "wardrobeItemId");
        assertThat(actions.snapshot("selection-user")).get()
                .extracting(FashionRecommendationActionStore.Snapshot::selectedRank)
                .isEqualTo(1);
        collector.finish();
    }

    @Test
    void attachesPersonalRealBoardInTheSameTurnAndCompletesDurableRender() {
        OutfitRecommendationService service = mock(OutfitRecommendationService.class);
        FashionSelectedOutfitService composer = mock(FashionSelectedOutfitService.class);
        OutfitRecommendationRepository repository = mock(OutfitRecommendationRepository.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("sync-user");
        FashionOutfitRecommendationTools tools = new FashionOutfitRecommendationTools(
                service, collector, AiTraceLogger.disabled());
        tools.setBoards(composer);
        tools.setRecommendationRepository(repository);
        tools.setRecommendationProperties(new OutfitRecommendationProperties());
        LocalImageAssetStore imageStore = new LocalImageAssetStore(
                Path.of("target", "test-sync-outfit-" + System.nanoTime()));
        LocalImageAssetStore.StoredImage stored =
                imageStore.saveGenerated("sync-user", "board", new byte[]{7, 8, 9}, null);
        FashionSelectedOutfitService.Board board =
                new FashionSelectedOutfitService.Board(stored, new byte[]{7, 8, 9});
        when(service.recommend(any())).thenReturn(result());
        when(composer.composeAllSafely(any(), any())).thenReturn(List.of(
                new FashionSelectedOutfitService.Composition(1, board, "")));

        String output = callback(tools).call("{}");
        ToolArtifactCollector.Snapshot snapshot = collector.finishSnapshot();

        assertThat(output).contains("真实单品拼接图已经一起发给你", "换一套")
                .doesNotContain("后台处理", "完成后会主动发", "公共 Look", "未调用概念生图");
        assertThat(snapshot.artifacts()).singleElement().satisfies(artifact ->
                assertThat(artifact.bytes()).containsExactly(7, 8, 9));
        verify(repository).completeRender(eq("internal-option"), eq(stored.assetId()), eq(stored.version()),
                eq(OutfitRenderStatus.FALLBACK), any(Instant.class));
    }

    @Test
    void sendsPinnedWardrobeItemsWithTheRecommendationAndCanShowThemAgain() {
        OutfitRecommendationService service = mock(OutfitRecommendationService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("identity-user");
        FashionOutfitRecommendationTools tools = new FashionOutfitRecommendationTools(
                service, collector, AiTraceLogger.disabled());
        FashionSelectedOutfitStore selections = new FashionSelectedOutfitStore();
        tools.setSelectedOutfits(selections);
        LocalImageAssetStore imageStore = new LocalImageAssetStore(
                Path.of("target", "test-pinned-items-" + System.nanoTime()));
        LocalImageAssetStore.StoredImage top = imageStore.saveGenerated(
                "identity-user", "top", new byte[]{11, 12, 13}, null);
        LocalImageAssetStore.StoredImage bottom = imageStore.saveGenerated(
                "identity-user", "bottom", new byte[]{21, 22, 23}, null);
        tools.setImageStore(imageStore);
        OutfitRecommendationResult recommendation = new OutfitRecommendationResult(
                "identity-run", 0L, List.of(new OutfitRecommendationResult.Option(
                "identity-option", 1, List.of(
                new OutfitRecommendationResult.Item(65L, "TOP", "灰色短袖T恤", "T_SHIRT", "GRAY",
                        289L, top.assetId(), top.version()),
                new OutfitRecommendationResult.Item(66L, "BOTTOM", "黑色印花宽松牛仔裤", "JEANS", "BLACK",
                        288L, bottom.assetId(), bottom.version())),
                90d, Map.of(), List.of(), "灰色短袖T恤 + 黑色印花宽松牛仔裤",
                OutfitRenderStatus.SUBMITTED, "", 0, "")), null, Instant.now());
        when(service.recommend(any())).thenReturn(recommendation);

        String first = callback(tools).call("{}");
        String second = callback(tools, "show_current_recommended_wardrobe_items").call("{}");

        assertThat(first).contains("2 件去重后的单品图", "完整衣柜", "不局限于刚才分页展示的 8 件");
        assertThat(second).contains("灰色短袖T恤", "黑色印花宽松牛仔裤", "对应的真实单品图片");
        assertThat(collector.finishSnapshot().artifacts()).hasSize(2)
                .extracting(artifact -> artifact.assetId())
                .contains(top.assetId(), bottom.assetId());
    }

    @Test
    void readsDurableRenderStatusAndReattachesCompletedRealBoard() {
        OutfitRecommendationService service = mock(OutfitRecommendationService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("status-user");
        FashionOutfitRecommendationTools tools = new FashionOutfitRecommendationTools(
                service, collector, AiTraceLogger.disabled());
        LocalImageAssetStore imageStore = new LocalImageAssetStore(
                Path.of("target", "test-outfit-status-" + System.nanoTime()));
        LocalImageAssetStore.StoredImage stored =
                imageStore.saveGenerated("status-user", "board", new byte[]{1, 2, 3}, null);
        tools.setImageStore(imageStore);
        when(service.latest("status-user")).thenReturn(java.util.Optional.of(completedResult(
                stored.assetId(), stored.version())));

        String output = callback(tools, "get_outfit_recommendation_status").call("{}");
        ToolArtifactCollector.Snapshot snapshot = collector.finishSnapshot();

        assertThat(output).contains("真实单品拼接图完成", "本轮已重新附上 1 张", "不是概念生图");
        assertThat(snapshot.artifacts()).hasSize(1);
        assertThat(snapshot.artifacts().getFirst().bytes()).containsExactly(1, 2, 3);
        assertThat(snapshot.evidence())
                .anyMatch(value -> value.toolName().equals("get_outfit_recommendation_status")
                        && value.provesTask());
    }

    @Test
    void explainsTheExactMixedSourcesFromTheCurrentDisplayedRecommendation() {
        OutfitRecommendationService service = mock(OutfitRecommendationService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("source-user");
        FashionOutfitRecommendationTools tools = new FashionOutfitRecommendationTools(
                service, collector, AiTraceLogger.disabled());
        FashionSelectedOutfitStore selections = new FashionSelectedOutfitStore();
        selections.open("source-user", "mixed-rec", "PERSONAL_WARDROBE_TO_EXTERNAL_CANDIDATE", List.of(
                new FashionSelectedOutfitStore.Option(1, List.of(
                        new FashionSelectedOutfitStore.Garment(
                                "PERSONAL_WARDROBE", 42L, "", "黑色直筒裤", "BOTTOM", "PANTS",
                                "BLACK", "source-user", "bottom-image", 2),
                        new FashionSelectedOutfitStore.Garment(
                                "EXTERNAL_CANDIDATE", 0L, "ext-top-7", "白色短袖", "TOP", "T_SHIRT",
                                "WHITE", "public", "top-image", 3)
                ), "黑色直筒裤 + 白色短袖", "SEMANTIC_VECTOR", List.of())));
        tools.setSelectedOutfits(selections);

        String output = callback(tools, "explain_current_outfit_sources").call("{\"optionRank\":1}");

        assertThat(output)
                .contains("第1套", "下装 黑色直筒裤：个人衣柜", "上衣 白色短袖：外部候选",
                        "没有重新搜索或猜测")
                .doesNotContain("42", "ext-top-7", "bottom-image", "top-image");
        assertThat(collector.finishSnapshot().evidence())
                .anyMatch(value -> value.toolName().equals("explain_current_outfit_sources")
                        && value.provesRetrieval() && value.count() == 1);
        verifyNoInteractions(service);
    }

    @Test
    void fallsBackToTheDurablePersonalRecommendationAfterProcessStateIsLost() {
        OutfitRecommendationService service = mock(OutfitRecommendationService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("durable-source-user");
        FashionOutfitRecommendationTools tools = new FashionOutfitRecommendationTools(
                service, collector, AiTraceLogger.disabled());
        when(service.latest("durable-source-user")).thenReturn(java.util.Optional.of(result()));

        String output = callback(tools, "explain_current_outfit_sources").call("{}");

        assertThat(output)
                .contains("第1套", "上衣 白色短袖：个人衣柜", "下装 深蓝直筒裤：个人衣柜",
                        "公共搭配数据只提供匹配证据")
                .doesNotContain("42", "43", "internal-option", "reference-1");
    }

    @Test
    void replacementRequestPassesTheCurrentPersonalOutfitAsAHardExclusion() {
        OutfitRecommendationService service = mock(OutfitRecommendationService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("replace-user");
        FashionOutfitRecommendationTools tools = new FashionOutfitRecommendationTools(
                service, collector, AiTraceLogger.disabled());
        com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore selections =
                new com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore();
        var top = new com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore.Garment(
                "PERSONAL_WARDROBE", 42L, "", "白色短袖", "TOP", "T_SHIRT",
                "WHITE", "replace-user", "top", 1);
        var bottom = new com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore.Garment(
                "PERSONAL_WARDROBE", 43L, "", "深蓝直筒裤", "BOTTOM", "PANTS",
                "NAVY", "replace-user", "bottom", 1);
        selections.open("replace-user", "old-rec", "PERSONAL_WARDROBE", List.of(
                new com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore.Option(
                        1, List.of(top, bottom), "旧方案", "SEMANTIC_VECTOR", List.of())));
        tools.setSelectedOutfits(selections);
        when(service.recommend(any(), eq(Set.of("BOTTOM=43|TOP=42")))).thenReturn(result());

        AgentSessionContext.set("replace-user", "session",
                "这几套我不太喜欢，还是从我的衣柜里换3套别的，刚才看过的不要再给我。");
        AgentSessionContext.setRoutePlan(replacementPlan());
        try {
            callback(tools).call("{\"limit\":1}");
        } finally {
            AgentSessionContext.clearRoutePlan();
            AgentSessionContext.clear();
            collector.finish();
        }

        verify(service).recommend(any(), eq(Set.of("BOTTOM=43|TOP=42")));
    }

    @Test
    void replacementUsesTheLimitChosenByTheRoutePlanner() {
        OutfitRecommendationService service = mock(OutfitRecommendationService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("replace-user");
        FashionOutfitRecommendationTools tools = new FashionOutfitRecommendationTools(
                service, collector, AiTraceLogger.disabled());
        FashionSelectedOutfitStore selections = new FashionSelectedOutfitStore();
        selections.open("replace-user", "old-rec", "PERSONAL_WARDROBE", List.of(
                new FashionSelectedOutfitStore.Option(1, List.of(
                        new FashionSelectedOutfitStore.Garment("PERSONAL_WARDROBE", 42L, "", "上衣", "TOP",
                                "TOP", "WHITE", "replace-user", "top", 1),
                        new FashionSelectedOutfitStore.Garment("PERSONAL_WARDROBE", 43L, "", "下装", "BOTTOM",
                                "BOTTOM", "BLACK", "replace-user", "bottom", 1)
                ), "旧方案", "SEMANTIC_VECTOR", List.of())));
        tools.setSelectedOutfits(selections);
        when(service.recommend(any(), eq(Set.of("BOTTOM=43|TOP=42")))).thenReturn(result());

        AgentSessionContext.set("replace-user", "session", "换一套试试");
        AgentSessionContext.setRoutePlan(replacementPlan());
        try {
            callback(tools).call("{\"limit\":1}");
        } finally {
            AgentSessionContext.clearRoutePlan();
            AgentSessionContext.clear();
            collector.finish();
        }

        ArgumentCaptor<OutfitRecommendationRequest> request =
                ArgumentCaptor.forClass(OutfitRecommendationRequest.class);
        verify(service).recommend(request.capture(), eq(Set.of("BOTTOM=43|TOP=42")));
        assertThat(request.getValue().maxResults()).isEqualTo(1);
    }

    private static LlmToolRoutePlanner.Plan replacementPlan() {
        return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of("recommend_outfits_from_wardrobe"), "", "MORE_OPTIONS", "MORE_OPTIONS",
                Set.of(), List.of(), "PERSONAL_WARDROBE", "UNSPECIFIED",
                LlmToolRoutePlanner.Constraints.empty(), List.of(), false, 1.0);
    }

    private static OutfitRecommendationResult result() {
        OutfitRecommendationResult.Item top = new OutfitRecommendationResult.Item(
                42L, "TOP", "白色短袖", "T_SHIRT", "WHITE", 101L, "img_top", 1);
        OutfitRecommendationResult.Item bottom = new OutfitRecommendationResult.Item(
                43L, "BOTTOM", "深蓝直筒裤", "STRAIGHT_PANTS", "NAVY", 102L, "img_bottom", 1);
        OutfitRecommendationResult.Evidence evidence = new OutfitRecommendationResult.Evidence(
                71L, "reference-1", "STRAIGHT_PANTS", "深蓝直筒裤", 0.82d);
        OutfitRecommendationResult.Option option = new OutfitRecommendationResult.Option(
                "internal-option", 1, List.of(top, bottom), 89.4d,
                Map.of("evidence", 0.91d, "color", 0.92d, "occasion", 0.85d),
                List.of(evidence), "白色短袖 + 深蓝直筒裤",
                OutfitRenderStatus.SUBMITTED, "", 0, "");
        return new OutfitRecommendationResult("run-internal", 42L, List.of(option), null, Instant.now());
    }

    private static OutfitRecommendationResult completedResult(String assetId, int version) {
        OutfitRecommendationResult base = result();
        OutfitRecommendationResult.Option original = base.options().getFirst();
        OutfitRecommendationResult.Option completed = new OutfitRecommendationResult.Option(
                original.optionId(), original.rank(), original.items(), original.totalScore(),
                original.scoreBreakdown(), original.evidence(), original.displaySummary(),
                OutfitRenderStatus.FALLBACK, assetId, version, "");
        return new OutfitRecommendationResult(base.recommendationId(), base.anchorWardrobeItemId(),
                List.of(completed), null, base.createdAt());
    }

    private static ToolCallback callback(Object tools) {
        return callback(tools, "recommend_outfits_from_wardrobe");
    }

    private static ToolCallback callback(Object tools, String name) {
        return java.util.Arrays.stream(ToolCallbacks.from(tools))
                .filter(callback -> callback.getToolDefinition().name()
                        .equals(name))
                .findFirst().orElseThrow();
    }
}
