package com.example.ykdsummer.fashion.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionVisualPreviewService;
import com.example.ykdsummer.fashion.application.FashionGarmentAnchorStore;
import com.example.ykdsummer.fashion.application.FashionQuoteReferenceStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import com.example.ykdsummer.fashion.runtime.FashionWardrobePreviewSelectionStore;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

class FashionVisualPreviewToolsCallbackTest {

    @Test
    void sendsTheCurrentUsersActiveTemplateAsAnImageArtifact() {
        FashionVisualPreviewService previews = mock(FashionVisualPreviewService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("managed:instance-a:wechat-user");
        FashionVisualPreviewTools tools = new FashionVisualPreviewTools(previews, new FashionWardrobePreviewSelectionStore(),
                collector, AiTraceLogger.disabled());
        when(previews.currentTemplate("managed:instance-a:wechat-user")).thenReturn(Optional.of(
                new FashionVisualPreviewService.TemplatePreview("通勤模板", "img_template", 2, new byte[]{1, 2, 3})));

        String message = callback(tools, "show_current_tryon_template").call("{}");

        List<AiArtifact> artifacts = collector.finish();
        assertThat(message).contains("已把当前启用的试衣模板照片发给你", "通勤模板");
        assertThat(artifacts).singleElement().satisfies(artifact -> {
            assertThat(artifact.type()).isEqualTo(AiArtifact.Type.IMAGE);
            assertThat(artifact.assetId()).isEqualTo("img_template");
            assertThat(artifact.version()).isEqualTo(2);
        });
        verify(previews).currentTemplate("managed:instance-a:wechat-user");
    }

    @Test
    void filtersTheCurrentUsersWardrobeAndReturnsOneCompositeImage() throws Exception {
        FashionVisualPreviewService previews = mock(FashionVisualPreviewService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("managed:instance-a:wechat-user");
        FashionVisualPreviewTools tools = new FashionVisualPreviewTools(previews, new FashionWardrobePreviewSelectionStore(),
                collector, AiTraceLogger.disabled());
        when(previews.countWardrobeItems(eq("managed:instance-a:wechat-user"), any(WardrobeSearchCriteria.class)))
                .thenReturn(2);
        when(previews.wardrobeItems(eq("managed:instance-a:wechat-user"), any(WardrobeSearchCriteria.class), eq(20)))
                .thenReturn(List.of(
                        preview(17L, "JEANS", "NAVY", Color.BLUE),
                        preview(18L, "JACKET", "GRAY", Color.GRAY)));

        String message = callback(tools, "show_wardrobe_items").call("""
                {"categoryCode":"裤子","color":"深蓝","styleTags":["通勤"],"limit":2}
                """);

        ArgumentCaptor<WardrobeSearchCriteria> criteria = ArgumentCaptor.forClass(WardrobeSearchCriteria.class);
        verify(previews).wardrobeItems(eq("managed:instance-a:wechat-user"), criteria.capture(), eq(20));
        assertThat(criteria.getValue().categoryCodes()).contains("JEANS", "STRAIGHT_PANTS");
        assertThat(criteria.getValue().color()).isEqualTo("NAVY");
        assertThat(criteria.getValue().styleTags()).contains("COMMUTE");
        assertThat(message).contains("这次按当前条件为你展示了 2 件真实衣橱单品", "已经全部展示完")
                .doesNotContain("换一批");
        List<AiArtifact> artifacts = collector.finish();
        assertThat(artifacts).singleElement().satisfies(artifact -> {
            assertThat(artifact.type()).isEqualTo(AiArtifact.Type.IMAGE);
            assertThat(artifact.bytes()).isNotEmpty();
            assertThat(artifact.assetId()).isBlank();
        });
    }

    @Test
    void explainsThatRecommendationsMayUseItemsBeyondTheVisibleWardrobePage() throws Exception {
        FashionVisualPreviewService previews = mock(FashionVisualPreviewService.class);
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("paged-wardrobe-user");
        FashionVisualPreviewTools tools = new FashionVisualPreviewTools(
                previews, new FashionWardrobePreviewSelectionStore(), collector, AiTraceLogger.disabled());
        when(previews.countWardrobeItems(eq("paged-wardrobe-user"), any(WardrobeSearchCriteria.class)))
                .thenReturn(24);
        when(previews.wardrobeItems(eq("paged-wardrobe-user"), any(WardrobeSearchCriteria.class), eq(20)))
                .thenReturn(List.of(
                        preview(78L, "BOTTOM", "BLACK", Color.BLACK),
                        preview(77L, "T_SHIRT", "BLACK", Color.DARK_GRAY),
                        preview(76L, "BOTTOM", "BLUE_GRAY", Color.GRAY),
                        preview(75L, "T_SHIRT", "WHITE", Color.WHITE),
                        preview(74L, "BOTTOM", "UNKNOWN", Color.LIGHT_GRAY),
                        preview(73L, "T_SHIRT", "WHITE", Color.WHITE),
                        preview(72L, "JEANS", "GRAY", Color.GRAY),
                        preview(71L, "T_SHIRT", "GRAY", Color.GRAY)));

        String message = callback(tools, "show_wardrobe_items").call("{}");

        assertThat(message).contains("共有 24 件", "本批先展示其中 8 件", "后面还有 16 件", "换一批",
                "检索全部 24 件");
    }

    @Test
    void mapsAPreviewPositionToTheExactWardrobeItemWithoutModelGuessing() throws Exception {
        FashionVisualPreviewService previews = mock(FashionVisualPreviewService.class);
        FashionWardrobePreviewSelectionStore selections = new FashionWardrobePreviewSelectionStore();
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("user-preview");
        FashionVisualPreviewTools tools = new FashionVisualPreviewTools(previews, selections, collector, AiTraceLogger.disabled());
        FashionGarmentAnchorStore anchors = new FashionGarmentAnchorStore();
        FashionQuoteReferenceStore quoteReferences = new FashionQuoteReferenceStore();
        quoteReferences.markPending("user-preview", "quoted-contact-sheet", "awaiting slot selection");
        tools.setGarmentAnchors(anchors);
        tools.setQuoteReferences(quoteReferences);
        List<FashionVisualPreviewService.WardrobePreview> displayed = List.of(
                preview(11L, "T_SHIRT", "WHITE", Color.WHITE), preview(12L, "SHIRT", "BLUE", Color.BLUE),
                preview(13L, "JEANS", "NAVY", Color.CYAN), preview(14L, "JACKET", "BLACK", Color.BLACK),
                preview(15L, "SHOES", "BROWN", Color.ORANGE));
        when(previews.countWardrobeItems(eq("user-preview"), any(WardrobeSearchCriteria.class)))
                .thenReturn(5);
        when(previews.wardrobeItems(eq("user-preview"), any(WardrobeSearchCriteria.class), eq(20)))
                .thenReturn(displayed);
        when(previews.wardrobeItem("user-preview", 15L)).thenReturn(java.util.Optional.of(displayed.get(4)));

        callback(tools, "show_wardrobe_items").call("{\"limit\":5}");
        String selection = callback(tools, "select_wardrobe_preview_item")
                .call("{\"pageNumber\":2,\"position\":\"左上\"}");

        assertThat(collector.finish()).hasSize(3);
        assertThat(selection).contains("已锁定第2页左上的衣橱单品", "这件真实单品图也发给你了")
                .doesNotContain("wardrobeItemId");
        assertThat(anchors.current("user-preview")).get().satisfies(anchor -> {
            assertThat(anchor.wardrobeItemId()).isEqualTo(15L);
            assertThat(anchor.imageSha256()).hasSize(64);
        });
        assertThat(quoteReferences.isBlocked("user-preview")).isFalse();
    }

    @Test
    void replacementBrowseExcludesEveryPreviouslyDisplayedWardrobeItem() throws Exception {
        FashionVisualPreviewService previews = mock(FashionVisualPreviewService.class);
        FashionWardrobePreviewSelectionStore selections = new FashionWardrobePreviewSelectionStore();
        ToolArtifactCollector collector = new ToolArtifactCollector();
        FashionVisualPreviewTools tools = new FashionVisualPreviewTools(
                previews, selections, collector, AiTraceLogger.disabled());
        WardrobeSearchCriteria criteria = WardrobeSearchCriteria.from(
                null, null, null, null, null, null, null, null);
        List<FashionVisualPreviewService.WardrobePreview> first = List.of(
                preview(11L, "T_SHIRT", "WHITE", Color.WHITE),
                preview(12L, "JEANS", "NAVY", Color.BLUE));
        List<FashionVisualPreviewService.WardrobePreview> second = List.of(
                preview(21L, "SHIRT", "GRAY", Color.GRAY),
                preview(22L, "PANTS", "BLACK", Color.BLACK));
        when(previews.wardrobeItems("user-preview", criteria, 2)).thenReturn(first);
        when(previews.wardrobeItemsExcluding("user-preview", criteria, Set.of(11L, 12L), 2))
                .thenReturn(second);

        FashionVisualPreviewTools.WardrobeDisplay initial =
                tools.prepareWardrobeDisplay("user-preview", criteria, 2, false);
        FashionVisualPreviewTools.WardrobeDisplay replacement =
                tools.prepareWardrobeDisplay("user-preview", criteria, 2, true);

        assertThat(initial.artifacts()).hasSize(1);
        assertThat(replacement.artifacts()).hasSize(1);
        assertThat(selections.seenItemIds("user-preview"))
                .containsExactlyInAnyOrder(11L, 12L, 21L, 22L);
        assertThat(selections.select("user-preview", 1, "左上"))
                .map(FashionWardrobePreviewSelectionStore.Selection::wardrobeItemId)
                .contains(21L);
        verify(previews).wardrobeItemsExcluding("user-preview", criteria, Set.of(11L, 12L), 2);
    }

    @Test
    void routesARecommendationReferenceAwayFromTheDefaultWardrobePage() {
        FashionVisualPreviewService previews = mock(FashionVisualPreviewService.class);
        FashionWardrobePreviewSelectionStore pageSelections = new FashionWardrobePreviewSelectionStore();
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("recommendation-user");
        FashionVisualPreviewTools tools = new FashionVisualPreviewTools(
                previews, pageSelections, collector, AiTraceLogger.disabled());
        FashionSelectedOutfitStore recommendations = new FashionSelectedOutfitStore();
        tools.setSelectedOutfits(recommendations);
        LocalImageAssetStore imageStore = new LocalImageAssetStore(
                Path.of("target", "test-recommendation-route-" + System.nanoTime()));
        LocalImageAssetStore.StoredImage top = imageStore.saveGenerated(
                "recommendation-user", "top", new byte[]{31, 32, 33}, null);
        LocalImageAssetStore.StoredImage bottom = imageStore.saveGenerated(
                "recommendation-user", "bottom", new byte[]{41, 42, 43}, null);
        tools.setImageStore(imageStore);
        recommendations.open("recommendation-user", "recommendation-run", "PERSONAL_WARDROBE", List.of(
                new FashionSelectedOutfitStore.Option(1, List.of(
                        new FashionSelectedOutfitStore.Garment("PERSONAL_WARDROBE", 65L, "", "灰色短袖T恤",
                                "TOP", "T_SHIRT", "GRAY", "recommendation-user", top.assetId(), top.version()),
                        new FashionSelectedOutfitStore.Garment("PERSONAL_WARDROBE", 66L, "", "黑色印花宽松牛仔裤",
                                "BOTTOM", "JEANS", "BLACK", "recommendation-user", bottom.assetId(), bottom.version())
                ), "灰色短袖T恤 + 黑色印花宽松牛仔裤", "SEMANTIC_VECTOR", List.of())));

        AgentSessionContext.set("recommendation-user", "session", "把刚才推荐的上衣和裤子原图发我看看");
        String message;
        try {
            message = callback(tools, "show_wardrobe_items").call("{}");
        } finally {
            AgentSessionContext.clear();
        }

        assertThat(message).contains("固定记录", "灰色短袖T恤", "对应的真实衣柜单品图片");
        assertThat(collector.finishSnapshot().artifacts()).hasSize(2)
                .extracting(AiArtifact::assetId)
                .containsExactly(top.assetId(), bottom.assetId());
        verifyNoInteractions(previews);
    }

    private static FashionVisualPreviewService.WardrobePreview preview(long id, String category, String color, Color fill)
            throws Exception {
        WardrobeItem item = new WardrobeItem(id, 9L, "instance-a", category, color, List.of(), List.of("COMMUTE"),
                "", "", List.of(), List.of(), "", "ACTIVE", "SUCCEEDED", 1, null,
                "USER_CONFIRMED", "", Instant.now(), Instant.now());
        return new FashionVisualPreviewService.WardrobePreview(item, "img_" + id, 1, image(fill));
    }

    private static byte[] image(Color color) throws Exception {
        BufferedImage image = new BufferedImage(80, 120, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(color);
            graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
        } finally {
            graphics.dispose();
        }
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        }
    }

    private static ToolCallback callback(Object tools, String name) {
        return java.util.Arrays.stream(ToolCallbacks.from(tools))
                .filter(callback -> callback.getToolDefinition().name().equals(name))
                .findFirst().orElseThrow();
    }
}
