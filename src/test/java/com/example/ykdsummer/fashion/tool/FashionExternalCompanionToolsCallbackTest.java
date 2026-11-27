package com.example.ykdsummer.fashion.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionDatasetCandidateService;
import com.example.ykdsummer.fashion.application.FashionExternalCompanionRecommendationService;
import com.example.ykdsummer.fashion.application.FashionExternalSelectionStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionExternalCompanionRecommendationResult;
import com.example.ykdsummer.fashion.domain.FashionExternalScenarioContext;
import com.example.ykdsummer.fashion.persistence.FashionSentArtifactBindingRepository.FashionSentArtifactBinding;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import javax.imageio.ImageIO;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

class FashionExternalCompanionToolsCallbackTest {
    @Test void modelSchemaBindsExplicitVisibleFiltersToBackend() {
        var recommendations=mock(FashionExternalCompanionRecommendationService.class);
        var candidates=mock(FashionDatasetCandidateService.class);var selections=new FashionExternalSelectionStore();var artifacts=new ToolArtifactCollector();
        var anchor=candidate("top","上衣","TOP","SHIRT",1);
        when(recommendations.recommend(any(),any(),any(),any(Integer.class),org.mockito.ArgumentMatchers.anySet(),any(com.example.ykdsummer.fashion.domain.FashionCompanionFilters.class)))
            .thenReturn(new FashionExternalCompanionRecommendationResult("r",anchor,"BOTTOM",null,"",List.of(),0,0));
        var tools=new FashionExternalCompanionTools(recommendations,candidates,selections,artifacts,AiTraceLogger.disabled());
        artifacts.begin("u");
        var cb=callback(tools,"recommend_external_companion_garments");
        assertThat(cb.getToolDefinition().inputSchema()).contains("filters","appearance","excluded","shape");
        cb.call("{\"targetCategoryCode\":\"BOTTOM\",\"limit\":6,\"filters\":{\"color\":\"BLUE\",\"fit\":\"REGULAR\",\"excluded\":{\"COLOR\":[\"BLACK\"]},\"shape\":{\"LEG_SHAPE\":\"STRAIGHT\"}}}");
        org.mockito.Mockito.verify(recommendations).recommend(org.mockito.ArgumentMatchers.eq("u"),org.mockito.ArgumentMatchers.eq("BOTTOM"),any(),org.mockito.ArgumentMatchers.eq(6),org.mockito.ArgumentMatchers.eq(java.util.Set.of()),
            org.mockito.ArgumentMatchers.argThat(f->f.color().equals("BLUE")&&f.fit().equals("REGULAR")&&f.excluded().get("COLOR").equals(List.of("BLACK"))&&f.shape().get("LEG_SHAPE").equals("STRAIGHT")));
        artifacts.finish();
    }

    @Test
    void attachesRealCandidateImagesAndStoresRanksBeforeAnyTryOnRequest() {
        FashionExternalCompanionRecommendationService recommendations =
                mock(FashionExternalCompanionRecommendationService.class);
        FashionDatasetCandidateService candidates = mock(FashionDatasetCandidateService.class);
        FashionExternalSelectionStore selections = new FashionExternalSelectionStore();
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        FashionExternalCandidate anchor = candidate("DATASET-LOOK-1-1", "牛仔马甲", "OUTERWEAR", "VEST", 1);
        FashionExternalCandidate companion = candidate("DATASET-LOOK-1-2", "米色休闲裤", "BOTTOM", "CASUAL_PANTS", 2);
        var result = new FashionExternalCompanionRecommendationResult(
                "rec-1", anchor, "BOTTOM",
                new FashionExternalScenarioContext("杭州", "明天", "杭州，31°C，多云", List.of("出游"), List.of("夏季"), List.of(), null),
                "与牛仔马甲搭配，杭州，31°C，寻找下装",
                List.of(new FashionExternalCompanionRecommendationResult.Option(
                        1, companion, .91, true, List.of("同一公共 Look 中的已验证搭配关系"))), 4, 1);
        when(recommendations.recommend(any(), any(), any(), any(Integer.class))).thenReturn(result);
        when(candidates.image(companion)).thenReturn(Optional.of(new byte[]{1, 2, 3}));

        FashionExternalCompanionTools tools = new FashionExternalCompanionTools(
                recommendations, candidates, selections, artifacts, AiTraceLogger.disabled());
        artifacts.begin("user-1");
        String response;
        try (var scope=com.example.ykdsummer.ai.orchestration.AgentSessionContext.open(
                new com.example.ykdsummer.ai.orchestration.AgentSessionContext.Snapshot(
                        "user-1","web","用户选中一件上衣，请推荐六件下装","",null))) {
            response = callback(tools, "recommend_external_companion_garments").call(
                    "{\"targetCategoryCode\":\"下装\",\"city\":\"杭州\",\"weatherSummary\":\"杭州，31°C，多云\",\"limit\":6}");
        }
        org.mockito.Mockito.verify(recommendations).recommend(org.mockito.ArgumentMatchers.eq("user-1"),
                org.mockito.ArgumentMatchers.eq("下装"),any(),org.mockito.ArgumentMatchers.eq(6));

        assertThat(response).contains("只检索了 BOTTOM", "真实外部单品图片", "没有调用 Kitty 生图");
        var snapshot = artifacts.finishSnapshot();
        var sent = snapshot.artifacts();
        assertThat(sent).hasSize(1);
        assertThat(sent.getFirst().selectionRank()).isEqualTo(1);
        assertThat(sent.getFirst().description()).contains("第1套");
        assertThat(snapshot.evidence()).anySatisfy(evidence -> {
            assertThat(evidence.kind()).isEqualTo("RETRIEVAL_COMPLETED");
            assertThat(evidence.toolName()).isEqualTo("recommend_external_companion_garments");
            assertThat(evidence.state()).isEqualTo("EXTERNAL_CANDIDATE");
            assertThat(evidence.count()).isEqualTo(1);
        });
        assertThat(selections.currentRecommendation("user-1")).get()
                .extracting(FashionExternalSelectionStore.Recommendation::recommendationId)
                .isEqualTo("rec-1");

        artifacts.begin("user-1");
        String selected = callback(tools, "select_external_companion_garment").call("{\"optionRank\":1}");
        assertThat(selected).contains("已锁定外部搭配第1套");
        artifacts.finish();
    }

    @Test
    void composesRealPixelsWithoutCallingAProvider() throws Exception {
        FashionExternalCompanionRecommendationService recommendations =
                mock(FashionExternalCompanionRecommendationService.class);
        FashionDatasetCandidateService candidates = mock(FashionDatasetCandidateService.class);
        FashionExternalSelectionStore selections = new FashionExternalSelectionStore();
        FashionSelectedOutfitStore selectedOutfits = new FashionSelectedOutfitStore();
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        FashionExternalCandidate anchor = candidate("DATASET-LOOK-4-1", "牛仔马甲", "OUTERWEAR", "VEST", 1);
        FashionExternalCandidate companion = candidate("DATASET-LOOK-4-2", "米色休闲裤", "BOTTOM", "CASUAL_PANTS", 2);
        selections.selectAnchor("user-board", new FashionSentArtifactBinding(
                "EXTERNAL_CANDIDATE", anchor.candidateCode(), "LOOK-4", 4L, 1, "a".repeat(64),
                "asset-1", 1, 1, Instant.now(), Instant.now().plusSeconds(600)));
        selections.openRecommendation("user-board", "rec-board", anchor.candidateCode(), List.of(
                new FashionExternalSelectionStore.RecommendationOption(1, companion.candidateCode())));
        when(candidates.findByCandidateCode(anchor.candidateCode())).thenReturn(Optional.of(anchor));
        when(candidates.findByCandidateCode(companion.candidateCode())).thenReturn(Optional.of(companion));
        byte[] image = png(Color.BLUE);
        when(candidates.image(anchor)).thenReturn(Optional.of(image));
        when(candidates.image(companion)).thenReturn(Optional.of(image));

        FashionExternalCompanionTools tools = new FashionExternalCompanionTools(
                recommendations, candidates, selections, artifacts, AiTraceLogger.disabled());
        tools.setSelectedOutfits(selectedOutfits);
        artifacts.begin("user-board");
        String response = callback(tools, "compose_external_outfit_board").call("{}");

        assertThat(response).contains("外部真实单品搭配板", "未调用 Kitty");
        var snapshot = artifacts.finishSnapshot();
        assertThat(snapshot.artifacts()).hasSize(1);
        assertThat(selectedOutfits.selected("user-board")).isPresent();
        assertThat(selectedOutfits.boardReadyForCurrentSelection("user-board")).isTrue();
        assertThat(selectedOutfits.selected("user-board").orElseThrow().garments())
                .extracting(FashionSelectedOutfitStore.Garment::scope)
                .containsExactly("EXTERNAL_CANDIDATE", "EXTERNAL_CANDIDATE");
        assertThat(snapshot.evidence()).anySatisfy(evidence -> {
            assertThat(evidence.kind()).isEqualTo("RETRIEVAL_COMPLETED");
            assertThat(evidence.toolName()).isEqualTo("compose_external_outfit_board");
            assertThat(evidence.state()).isEqualTo("EXTERNAL_CANDIDATE");
            assertThat(evidence.count()).isEqualTo(1);
        });
    }

    private static FashionExternalCandidate candidate(String code, String name, String category, String subCategory,
            int index) {
        return new FashionExternalCandidate(code, name, category, subCategory, "UNISEX", "BEIGE", List.of(),
                List.of("CASUAL"), List.of("SUMMER"), List.of("TRAVEL"), "RELAXED", "SOLID", 1,
                "LOOK-1", 1L, index, .9, "asset-" + index, 1, "image/png", "", "a".repeat(64));
    }

    private static ToolCallback callback(Object tools, String name) {
        return java.util.Arrays.stream(ToolCallbacks.from(tools))
                .filter(callback -> callback.getToolDefinition().name().equals(name))
                .findFirst().orElseThrow();
    }

    private static byte[] png(Color color) throws Exception {
        BufferedImage image = new BufferedImage(24, 24, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D graphics = image.createGraphics();
        graphics.setColor(color);
        graphics.fillRect(0, 0, 24, 24);
        graphics.dispose();
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        }
    }
}
