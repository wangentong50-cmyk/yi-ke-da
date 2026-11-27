package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.ai.service.MultiImageEditPlanner;
import com.example.ykdsummer.ai.tool.ImageTools;
import com.example.ykdsummer.ai.tool.ImageTaskCompletionPublisher;
import com.example.ykdsummer.ai.tool.ImageTaskRunner;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionImageGenerationGate;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.test.util.ReflectionTestUtils;

/** 验证图片 Tool 能创建可查询的任务和图片资产，而不是在本轮直接交付附件。 */
class ImageToolsCallbackTest {

    @Test
    void modelToolCallsCreateAndReviseTrackedImage() throws Exception {
        AiImageGenerationService imageService = mock(AiImageGenerationService.class);
        when(imageService.generate(eq("image-user"), anyString())).thenReturn(
                AiImageGenerationService.Result.image(new byte[]{1, 2, 3})
        );
        when(imageService.revise(eq("image-user"), anyString(), anyString())).thenReturn(
                AiImageGenerationService.Result.image(new byte[]{4, 5, 6})
        );
        LocalImageAssetStore store = new LocalImageAssetStore(Files.createTempDirectory("image-tool-assets"));
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTaskStatusStore taskStore = new ImageTaskStatusStore();
        ImageTools tools = new ImageTools(imageService, store, artifacts, ImageInspectionService.unavailable(),
                taskStore, AiTraceLogger.disabled());

        String generated = callback(tools, "generate_image")
                .call("{\"prompt\":\"一只戴围巾的橘猫，水彩风格\"}");
        String assetId = store.current("image-user").orElseThrow().assetId();
        String revised = callback(tools, "create_image_revision")
                .call("{\"assetId\":\"" + assetId + "\",\"prompt\":\"保留橘猫，围巾改成蓝色\"}");

        assertThat(generated).contains("图片任务已提交后台", "任务编号", "执行中");
        assertThat(revised).contains("图片修改任务已提交后台", "任务编号", "执行中");
        assertThat(store.current("image-user").orElseThrow().version()).isEqualTo(2);
        assertThat(taskStore.recent("image-user", 8))
                .extracting(ImageTaskStatusStore.ImageTask::status)
                .containsExactly(ImageTaskStatusStore.Status.SUCCEEDED, ImageTaskStatusStore.Status.SUCCEEDED);
        assertThat(artifacts.finish()).isEmpty();
        verify(imageService).generate(eq("image-user"), anyString());
        verify(imageService).revise(eq("image-user"), anyString(), anyString());
    }

    static java.util.stream.Stream<String> photoShadeLabels(){return com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.shades().keySet().stream();}
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.MethodSource("photoShadeLabels")
    void everyPhotoShadeIsRenderedByTheActualImageTool(String color,@org.junit.jupiter.api.io.TempDir Path directory)throws Exception {
        var bitmap=new java.awt.image.BufferedImage(100,100,java.awt.image.BufferedImage.TYPE_INT_RGB);int rgb=Integer.parseInt(com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.hex(color).substring(1),16);for(int y=0;y<100;y++)for(int x=0;x<100;x++)bitmap.setRGB(x,y,rgb);var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(bitmap,"png",bytes);
        var store=new LocalImageAssetStore(directory);store.saveIncoming("image-user","original",bytes.toByteArray(),"image/png");var inspection=mock(ImageInspectionService.class);
        when(inspection.inspect(any(),anyString())).thenReturn("{\"status\":\"GARMENTS_FOUND\",\"summary\":\"衣物\",\"garments\":[{\"category\":\"TOP\",\"color\":\""+color+"\",\"pattern\":\"SOLID\",\"confidence\":1,\"polygon\":[[0.1,0.1],[0.8,0.1],[0.8,0.7],[0.1,0.7]]}]}");
        when(inspection.inspectGarmentColorRegions(any(),anyString(),org.mockito.ArgumentMatchers.anyList(),anyString(),any())).thenReturn("{\"reviews\":[{\"anchorId\":\"garment-1\",\"category\":\"TOP\",\"categoryConfidence\":1,\"categoryDecision\":\"CONFIRMED\",\"regionDecision\":\"VALID\",\"regionConfidence\":1,\"representativeBase\":true,\"colorDecision\":\"CONFIRMED\",\"primaryColor\":\""+color+"\",\"colorConfidence\":1,\"secondaryColors\":[]}]}");
        var artifacts=new ToolArtifactCollector();artifacts.begin("image-user");var tools=new ImageTools(mock(AiImageGenerationService.class),store,artifacts,inspection);ReflectionTestUtils.setField(tools,"temporaryGarmentImageAnalyzer",new TemporaryGarmentImageAnalyzer(store,inspection,new ObjectMapper()));AgentSessionContext.set("image-user","session","识别衣物");
        try{assertThat(callbackText(tools,"analyze_image_garments")).contains(com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.label(color));}finally{AgentSessionContext.clear();artifacts.finish();}
    }

    @Test
    void temporaryGarmentToolReturnsUserSafeFactsWithoutAnnotatingTheUpload() throws Exception {
        LocalImageAssetStore store = org.mockito.Mockito.spy(
                new LocalImageAssetStore(Files.createTempDirectory("temporary-garment-tool")));
        StoredImage uploaded = store.saveIncoming("image-user", "incoming", new byte[]{7, 7}, "image/png");
        String originalTags = uploaded.tags();
        ImageInspectionService inspection = mock(ImageInspectionService.class);
        when(inspection.inspect(any(), anyString())).thenReturn("""
                {"status":"GARMENTS_FOUND","summary":"一件上衣","garments":[
                  {"category":"TOP","color":"BLUE","pattern":"UNKNOWN","visibleDescription":"蓝色上衣",
                   "region":"上半身","confidence":0.83}]}
                """);
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTools tools = new ImageTools(mock(AiImageGenerationService.class), store, artifacts, inspection);
        TemporaryGarmentImageAnalyzer analyzer =
                new TemporaryGarmentImageAnalyzer(store, inspection, new ObjectMapper());
        ReflectionTestUtils.setField(tools, "temporaryGarmentImageAnalyzer", analyzer);

        AgentSessionContext.set("image-user", "session-a", "帮我搭配一下");
        try {
            String result = callbackText(tools, "analyze_image_garments");

            assertThat(result).contains("需要用户确认", "不能将这些未确认结果作为检索锚点")
                    .doesNotContain("图片识别到以下衣物", "83%", "置信度", "assetId",
                            "userScope", "turnBinding", "contentHash", "schemaVersion", "上半身");
            assertThat(store.find("image-user", uploaded.assetId(), uploaded.version()).orElseThrow().tags())
                    .isEqualTo(originalTags);
            TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
            var pending=analyzer.analyze("image-user", "session-a", "帮我搭配一下", uploaded.assetId(), uploaded.version());
            references.rememberAnalysis("image-user",pending);references.remember("image-user",pending);
            assertThat(references.active("image-user",store)).isEmpty();
            assertThat(references.contextFor("image-user", store))
                    .contains("NEEDS_CONFIRMATION")
                    .doesNotContain(" | temporaryReference=")
                    .doesNotContain("83%", "confidence=", "assetId=");
            verify(inspection, times(2)).inspect(any(), anyString());
            verify(store, org.mockito.Mockito.never()).annotate(
                    anyString(), anyString(), anyString());
            assertThat(artifacts.finishSnapshot().evidence())
                    .contains(com.example.ykdsummer.ai.model.ToolExecutionEvidence
                            .imageInspected("analyze_image_garments"));
        } finally {
            AgentSessionContext.clear();
            artifacts.finish();
        }
    }

    @Test
    void temporaryGarmentToolReusesAutomaticInboundAnalysisForTheExactImageVersion() throws Exception {
        LocalImageAssetStore store = new LocalImageAssetStore(
                Files.createTempDirectory("temporary-garment-cached-analysis"));
        StoredImage uploaded = store.saveIncoming("image-user", "incoming", new byte[]{8, 8}, "image/png");
        ImageInspectionService inspection = mock(ImageInspectionService.class);
        TemporaryGarmentImageAnalyzer analyzer =
                new TemporaryGarmentImageAnalyzer(store, inspection, new ObjectMapper());
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        references.rememberAnalysis("image-user", new TemporaryGarmentImageAnalyzer.Result(
                TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
                TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                com.example.ykdsummer.common.security.OpaqueUserKey.from("image-user"),
                "inbound-turn", uploaded.assetId(), uploaded.version(), uploaded.contentHash(),
                "一件蓝色上衣", List.of(new TemporaryGarmentImageAnalyzer.Garment(
                "garment-1", "TOP", "BLUE", "SOLID", "蓝色上衣", "上半身",
                new java.math.BigDecimal("0.9")))));
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTools tools = new ImageTools(mock(AiImageGenerationService.class), store, artifacts, inspection);
        ReflectionTestUtils.setField(tools, "temporaryGarmentImageAnalyzer", analyzer);
        ReflectionTestUtils.setField(tools, "temporaryGarmentReferences", references);

        AgentSessionContext.set("image-user", "session-follow-up", "看看刚才那件衣服");
        try {
            String result = callbackText(tools, "analyze_image_garments");

            assertThat(result).contains("蓝色上衣");
            verify(inspection, org.mockito.Mockito.never()).inspect(any(), anyString());
        } finally {
            AgentSessionContext.clear();
            artifacts.finish();
        }
    }

    @Test
    void temporaryCandidatePreviewSendsExactDistinctUploadsAndSelectionKeepsExactVersion() throws Exception {
        LocalImageAssetStore store = new LocalImageAssetStore(
                Files.createTempDirectory("temporary-garment-candidate-preview"));
        StoredImage first = store.saveIncoming("image-user", "first top", new byte[]{1, 2}, "image/png");
        StoredImage second = store.saveIncoming("image-user", "second top", new byte[]{3, 4}, "image/png");
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        var firstReference = references.remember("image-user", new TemporaryGarmentImageAnalyzer.Result(
                TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND, TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                com.example.ykdsummer.common.security.OpaqueUserKey.from("image-user"), "turn-a",
                first.assetId(), first.version(), first.contentHash(), "",
                List.of(new TemporaryGarmentImageAnalyzer.Garment("garment-1", "TOP", "BLUE",
                        "SOLID", "蓝色上衣", "上半身", new java.math.BigDecimal("0.91"))))).getFirst();
        var secondReference = references.remember("image-user", new TemporaryGarmentImageAnalyzer.Result(
                TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND, TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                com.example.ykdsummer.common.security.OpaqueUserKey.from("image-user"), "turn-b",
                second.assetId(), second.version(), second.contentHash(), "",
                List.of(new TemporaryGarmentImageAnalyzer.Garment("garment-1", "TOP", "BLACK",
                        "SOLID", "黑色上衣", "上半身", new java.math.BigDecimal("0.89"))))).getFirst();
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTools tools = new ImageTools(mock(AiImageGenerationService.class), store, artifacts,
                ImageInspectionService.unavailable());
        ReflectionTestUtils.setField(tools, "temporaryGarmentReferences", references);

        try {
            String shown = tools.showTemporaryGarmentCandidates(
                    firstReference.id() + "," + secondReference.id());

            assertThat(shown).contains("选第几张");
            var sent = artifacts.finishSnapshot().artifacts();
            assertThat(sent).hasSize(2);
            assertThat(sent).extracting(AiArtifact::assetId, AiArtifact::version)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple(first.assetId(), first.version()),
                            org.assertj.core.groups.Tuple.tuple(second.assetId(), second.version()));
            assertThat(sent.get(0).bytes()).containsExactly((byte) 1, (byte) 2);
            assertThat(sent.get(1).bytes()).containsExactly((byte) 3, (byte) 4);

            artifacts.begin("image-user");
            assertThat(tools.selectTemporaryGarmentCandidate("2")).contains("黑色上衣");
            assertThat(references.selected("image-user", store)).get()
                    .extracting(TemporaryGarmentReferenceStore.Reference::assetId)
                    .isEqualTo(second.assetId());
            assertThat(references.selected("another-user", store)).isEmpty();
        } finally {
            artifacts.finish();
        }
    }

    @Test
    void temporaryCandidatePreviewDoesNotCreateMisalignedChoicesForTheSameImage() throws Exception {
        LocalImageAssetStore store = new LocalImageAssetStore(
                Files.createTempDirectory("temporary-garment-same-image"));
        StoredImage uploaded = store.saveIncoming("image-user", "two garments", new byte[]{5, 6}, "image/png");
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        var choices = references.remember("image-user", new TemporaryGarmentImageAnalyzer.Result(
                TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND, TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                com.example.ykdsummer.common.security.OpaqueUserKey.from("image-user"), "turn-a",
                uploaded.assetId(), uploaded.version(), uploaded.contentHash(), "",
                List.of(
                        new TemporaryGarmentImageAnalyzer.Garment("garment-1", "TOP", "BLUE",
                                "SOLID", "蓝色上衣", "上半身", new java.math.BigDecimal("0.91")),
                        new TemporaryGarmentImageAnalyzer.Garment("garment-2", "BOTTOM", "BLACK",
                                "SOLID", "黑色下装", "下半身", new java.math.BigDecimal("0.89")))));
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTools tools = new ImageTools(mock(AiImageGenerationService.class), store, artifacts,
                ImageInspectionService.unavailable());
        ReflectionTestUtils.setField(tools, "temporaryGarmentReferences", references);

        try {
            String result = tools.showTemporaryGarmentCandidates(
                    choices.get(0).id() + "," + choices.get(1).id());

            assertThat(result).contains("来自同一张图片");
            assertThat(artifacts.finish()).isEmpty();
            assertThat(references.pendingChoice("image-user", store)).isEmpty();
        } finally {
            artifacts.finish();
        }
    }

    @Test
    void externalCandidateSelectionUsesTheOriginalTemporaryAnchor() throws Exception {
        LocalImageAssetStore store = new LocalImageAssetStore(
                Files.createTempDirectory("external-candidate-selection"));
        StoredImage anchorImage = store.saveIncoming("image-user", "anchor", new byte[]{9, 9}, "image/png");
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        var anchor = references.remember("image-user", new TemporaryGarmentImageAnalyzer.Result(
                TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
                TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                com.example.ykdsummer.common.security.OpaqueUserKey.from("image-user"),
                "turn-anchor", anchorImage.assetId(), anchorImage.version(), anchorImage.contentHash(),
                "一件上衣", List.of(new TemporaryGarmentImageAnalyzer.Garment(
                        "garment-1", "TOP", "BLACK", "SOLID", "黑色上衣", "上半身",
                        new java.math.BigDecimal("0.9"))))).getFirst();
        var candidate = new TemporaryGarmentReferenceStore.ExternalCandidate(
                "DATASET-1", "灰色长裤", "BOTTOM", "CASUAL_PANTS",
                "dataset-1", 1, "EXACT", "ACCEPTED");
        references.rememberExternalCandidates("image-user", anchor.id(), "COMPANION",
                "BOTTOM", "找裤子", "", List.of(candidate));

        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTools tools = new ImageTools(mock(AiImageGenerationService.class), store, artifacts,
                ImageInspectionService.unavailable());
        ReflectionTestUtils.setField(tools, "temporaryGarmentReferences", references);

        try {
            assertThat(tools.selectTemporaryGarmentCandidate("1"))
                    .contains("灰色长裤");
            assertThat(references.selectedExternalCandidate("image-user")).contains(candidate);
        } finally {
            artifacts.finish();
        }
    }

    @Test
    void externalCandidateSelectionIsRejectedWhenTheTemporaryAnchorExpired() throws Exception {
        LocalImageAssetStore anchorStore = new LocalImageAssetStore(
                Files.createTempDirectory("external-candidate-expired-anchor"));
        StoredImage anchorImage = anchorStore.saveIncoming("image-user", "anchor", new byte[]{10, 10}, "image/png");
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        var anchor = references.remember("image-user", new TemporaryGarmentImageAnalyzer.Result(
                TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
                TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                com.example.ykdsummer.common.security.OpaqueUserKey.from("image-user"),
                "turn-anchor", anchorImage.assetId(), anchorImage.version(), anchorImage.contentHash(),
                "一件上衣", List.of(new TemporaryGarmentImageAnalyzer.Garment(
                        "garment-1", "TOP", "BLACK", "SOLID", "黑色上衣", "上半身",
                        new java.math.BigDecimal("0.9"))))).getFirst();
        var candidate = new TemporaryGarmentReferenceStore.ExternalCandidate(
                "DATASET-1", "灰色长裤", "BOTTOM", "CASUAL_PANTS",
                "dataset-1", 1, "EXACT", "ACCEPTED");
        references.rememberExternalCandidates("image-user", anchor.id(), "COMPANION",
                "BOTTOM", "找裤子", "", List.of(candidate));

        LocalImageAssetStore expiredStore = mock(LocalImageAssetStore.class);
        when(expiredStore.find("image-user", anchor.assetId(), anchor.version()))
                .thenReturn(Optional.empty());
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTools tools = new ImageTools(mock(AiImageGenerationService.class), expiredStore, artifacts,
                ImageInspectionService.unavailable());
        ReflectionTestUtils.setField(tools, "temporaryGarmentReferences", references);

        try {
            assertThat(tools.selectTemporaryGarmentCandidate("1"))
                    .contains("已过期或序号无效");
            assertThat(references.selectedExternalCandidate("image-user")).isEmpty();
            assertThat(references.pendingExternalCandidates("image-user")).isEmpty();
        } finally {
            artifacts.finish();
        }
    }

    @Test
    void externalCandidateSelectionCannotCrossUsers() throws Exception {
        LocalImageAssetStore store = new LocalImageAssetStore(
                Files.createTempDirectory("external-candidate-user-scope"));
        StoredImage anchorImage = store.saveIncoming("user-a", "anchor", new byte[]{11, 11}, "image/png");
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        var anchor = references.remember("user-a", new TemporaryGarmentImageAnalyzer.Result(
                TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
                TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                com.example.ykdsummer.common.security.OpaqueUserKey.from("user-a"),
                "turn-anchor", anchorImage.assetId(), anchorImage.version(), anchorImage.contentHash(),
                "一件上衣", List.of(new TemporaryGarmentImageAnalyzer.Garment(
                        "garment-1", "TOP", "BLACK", "SOLID", "黑色上衣", "上半身",
                        new java.math.BigDecimal("0.9"))))).getFirst();
        var candidate = new TemporaryGarmentReferenceStore.ExternalCandidate(
                "DATASET-1", "灰色长裤", "BOTTOM", "CASUAL_PANTS",
                "dataset-1", 1, "EXACT", "ACCEPTED");
        references.rememberExternalCandidates("user-a", anchor.id(), "COMPANION",
                "BOTTOM", "找裤子", "", List.of(candidate));

        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("user-b");
        ImageTools tools = new ImageTools(mock(AiImageGenerationService.class), store, artifacts,
                ImageInspectionService.unavailable());
        ReflectionTestUtils.setField(tools, "temporaryGarmentReferences", references);

        try {
            assertThat(tools.selectTemporaryGarmentCandidate("1"))
                    .contains("候选选择会话已失效");
            assertThat(references.selectedExternalCandidate("user-a")).isEmpty();
        } finally {
            artifacts.finish();
        }
    }

    @Test
    void temporaryGarmentToolReportsNonClothingWithoutInventingGarments() throws Exception {
        LocalImageAssetStore store = new LocalImageAssetStore(
                Files.createTempDirectory("temporary-garment-non-clothing"));
        store.saveIncoming("image-user", "snack", new byte[]{3}, "image/png");
        ImageInspectionService inspection = mock(ImageInspectionService.class);
        when(inspection.inspect(any(), anyString())).thenReturn(
                "{\"status\":\"NO_CLOTHING\",\"summary\":\"没有可靠识别到衣物\",\"garments\":[]}");
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTools tools = new ImageTools(mock(AiImageGenerationService.class), store, artifacts, inspection);
        ReflectionTestUtils.setField(tools, "temporaryGarmentImageAnalyzer",
                new TemporaryGarmentImageAnalyzer(store, inspection, new ObjectMapper()));
        AgentSessionContext.set("image-user", "session-a", "帮我看看图片");
        try {
            String result = callbackText(tools, "analyze_image_garments");

            assertThat(result).isEqualTo("图片识别完成：这张图片里没有看到衣物。");
            assertThat(artifacts.finishSnapshot().evidence())
                    .contains(com.example.ykdsummer.ai.model.ToolExecutionEvidence
                            .imageInspected("analyze_image_garments"));
        } finally {
            AgentSessionContext.clear();
            artifacts.finish();
        }
    }

    @Test
    void temporaryGarmentToolKeepsUncertainImageOutOfTemporaryReferences() throws Exception {
        LocalImageAssetStore store = new LocalImageAssetStore(
                Files.createTempDirectory("temporary-garment-uncertain"));
        store.saveIncoming("image-user", "blurry upload", new byte[]{8, 3}, "image/png");
        ImageInspectionService inspection = mock(ImageInspectionService.class);
        when(inspection.inspect(any(), anyString())).thenReturn(
                "{\"status\":\"UNCERTAIN\",\"summary\":\"画面模糊且衣物被遮挡\",\"garments\":[]}");
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTools tools = new ImageTools(mock(AiImageGenerationService.class), store, artifacts, inspection);
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        ReflectionTestUtils.setField(tools, "temporaryGarmentImageAnalyzer",
                new TemporaryGarmentImageAnalyzer(store, inspection, new ObjectMapper()));
        ReflectionTestUtils.setField(tools, "temporaryGarmentReferences", references);
        AgentSessionContext.set("image-user", "session-a", "帮我搭配一下");
        try {
            String result = callbackText(tools, "analyze_image_garments");

            assertThat(result).contains("暂时不能确定", "更清晰")
                    .doesNotContain("没有看到衣物");
            assertThat(references.active("image-user", store)).isEmpty();
            assertThat(artifacts.finishSnapshot().evidence())
                    .contains(com.example.ykdsummer.ai.model.ToolExecutionEvidence
                            .imageInspected("analyze_image_garments"));
        } finally {
            AgentSessionContext.clear();
            artifacts.finish();
        }
    }

    @Test
    void temporaryGarmentToolDoesNotGuessAmongMultipleCurrentAttachments() throws Exception {
        LocalImageAssetStore store = new LocalImageAssetStore(Files.createTempDirectory("temporary-garment-ambiguous"));
        store.saveIncoming("image-user", "first", new byte[]{1}, "image/png");
        store.saveIncoming("image-user", "second", new byte[]{2}, "image/png");
        ImageInspectionService inspection = mock(ImageInspectionService.class);
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTools tools = new ImageTools(mock(AiImageGenerationService.class), store, artifacts, inspection);
        ReflectionTestUtils.setField(tools, "temporaryGarmentImageAnalyzer",
                new TemporaryGarmentImageAnalyzer(store, inspection, new ObjectMapper()));
        AgentSessionContext.set("image-user", "session-a",
                "帮我搭配一下\n## 本轮图片资源\n- image assetId=img_123456789012，版本 v1\n"
                        + "- image assetId=img_abcdefghijkl，版本 v2");
        try {
            String result = callbackText(tools, "analyze_image_garments");
            assertThat(result).contains("多张图片", "assetId", "版本号");
            verify(inspection, org.mockito.Mockito.never()).inspect(any(), anyString());
        } finally {
            AgentSessionContext.clear();
            artifacts.finish();
        }
    }

    @Test
    void unavailableTemporaryGarmentAnalysisDoesNotRecordSuccessfulInspectionEvidence() throws Exception {
        LocalImageAssetStore store = new LocalImageAssetStore(
                Files.createTempDirectory("temporary-garment-unavailable"));
        store.saveIncoming("image-user", "unavailable", new byte[]{4}, "image/png");
        ImageInspectionService inspection = mock(ImageInspectionService.class);
        when(inspection.inspect(any(), anyString())).thenReturn(
                ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTools tools = new ImageTools(mock(AiImageGenerationService.class), store, artifacts, inspection);
        ReflectionTestUtils.setField(tools, "temporaryGarmentImageAnalyzer",
                new TemporaryGarmentImageAnalyzer(store, inspection, new ObjectMapper()));
        AgentSessionContext.set("image-user", "session-a", "帮我看看图片");
        try {
            String result = callbackText(tools, "analyze_image_garments");

            assertThat(result).contains("暂时无法完成临时服装识别");
            assertThat(artifacts.finishSnapshot().evidence())
                    .doesNotContain(com.example.ykdsummer.ai.model.ToolExecutionEvidence
                            .imageInspected("analyze_image_garments"));
        } finally {
            AgentSessionContext.clear();
            artifacts.finish();
        }
    }

    @Test
    void multiImageRevisionValidatesAllAssetsAndSendsAllReferencesToProvider() throws Exception {
        AiImageGenerationService imageService = mock(AiImageGenerationService.class);
        when(imageService.revise(eq("image-user"), anyString(), org.mockito.ArgumentMatchers.<List<String>>any()))
                .thenReturn(AiImageGenerationService.Result.image(new byte[]{9, 8, 7}));
        LocalImageAssetStore store = new LocalImageAssetStore(Files.createTempDirectory("multi-image-tool-assets"));
        StoredImage first = store.saveIncoming("image-user", "人物图", new byte[]{1}, "image/png");
        StoredImage second = store.saveIncoming("image-user", "上衣图", new byte[]{2}, "image/png");
        StoredImage third = store.saveIncoming("image-user", "裤子图", new byte[]{3}, "image/png");
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTaskStatusStore taskStore = new ImageTaskStatusStore();
        ImageTools tools = new ImageTools(imageService, store, artifacts, ImageInspectionService.unavailable(),
                taskStore, AiTraceLogger.disabled());

        String result = callback(tools, "create_multi_image_revision")
                .call("{\"imageAssetIds\":[\"" + first.assetId() + "\",\""
                        + second.assetId() + "\",\"" + third.assetId() + "\"],"
                        + "\"prompt\":\"用第二张上衣换到第一张人物图上，第三张裤子保持不变\"}");

        assertThat(result).contains("多图片编辑任务已提交后台", "任务编号", "执行中");
        ImageTaskStatusStore.ImageTask task = taskStore.latest("image-user").orElseThrow();
        assertThat(task.operation()).isEqualTo(ImageTaskStatusStore.Operation.MULTI_REVISION);
        assertThat(task.status()).isEqualTo(ImageTaskStatusStore.Status.SUCCEEDED);
        assertThat(task.sourceAssetId()).isEqualTo(first.assetId() + "|" + second.assetId() + "|" + third.assetId());
        org.mockito.ArgumentCaptor<List<String>> urls = org.mockito.ArgumentCaptor.forClass(List.class);
        org.mockito.ArgumentCaptor<String> prompt = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(imageService).revise(eq("image-user"), prompt.capture(), urls.capture());
        assertThat(prompt.getValue()).contains("供应商第1张=原始第1张", first.assetId(),
                "供应商第2张=原始第2张", second.assetId(), "供应商第3张=原始第3张", third.assetId());
        assertThat(urls.getValue()).containsExactly(
                store.imageEditReference(first), store.imageEditReference(second), store.imageEditReference(third));
        assertThat(store.latest("image-user", first.assetId()).orElseThrow().version()).isEqualTo(2);
        assertThat(artifacts.finish().stream().anyMatch(value -> value.type() == AiArtifact.Type.IMAGE)).isFalse();
    }

    @Test
    void explicitPersonAnchorIsSentFirstAndReceivesTheNewVersion() throws Exception {
        AiImageGenerationService imageService = mock(AiImageGenerationService.class);
        when(imageService.revise(eq("image-user"), anyString(), org.mockito.ArgumentMatchers.<List<String>>any()))
                .thenReturn(AiImageGenerationService.Result.image(new byte[]{6, 6, 6}));
        LocalImageAssetStore store = new LocalImageAssetStore(Files.createTempDirectory("multi-image-person-base"));
        StoredImage pants = store.saveIncoming("image-user", "裤子图", new byte[]{1}, "image/png");
        StoredImage person = store.saveIncoming("image-user", "人物图", new byte[]{2}, "image/png");
        StoredImage top = store.saveIncoming("image-user", "上衣图", new byte[]{3}, "image/png");
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTaskStatusStore taskStore = new ImageTaskStatusStore();
        ImageTools tools = new ImageTools(imageService, store, artifacts, ImageInspectionService.unavailable(),
                taskStore, AiTraceLogger.disabled());

        tools.createMultiImageRevision(
                pants.assetId() + "," + person.assetId() + "," + top.assetId(),
                "用第3张图片里的上衣，换到第2张图片的人物身上；第1张图片里的裤子保持不变。保持第2张图片的人物脸、动作和背景不变。");

        org.mockito.ArgumentCaptor<List<String>> urls = org.mockito.ArgumentCaptor.forClass(List.class);
        org.mockito.ArgumentCaptor<String> prompt = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(imageService).revise(eq("image-user"), prompt.capture(), urls.capture());
        assertThat(urls.getValue()).containsExactly(
                store.imageEditReference(person), store.imageEditReference(pants), store.imageEditReference(top));
        assertThat(prompt.getValue()).contains("供应商第1张=原始第2张", "主体/人物基准");
        assertThat(store.latest("image-user", person.assetId()).orElseThrow().version()).isEqualTo(2);
        assertThat(store.latest("image-user", pants.assetId()).orElseThrow().version()).isEqualTo(1);
        artifacts.finish();
    }

    @Test
    void multiImageRevisionUsesTheExactPlannedBaseVersionInsteadOfLatest() throws Exception {
        AiImageGenerationService imageService = mock(AiImageGenerationService.class);
        when(imageService.revise(eq("image-user"), anyString(), org.mockito.ArgumentMatchers.<List<String>>any()))
                .thenReturn(AiImageGenerationService.Result.image(new byte[]{4, 4, 4}));
        LocalImageAssetStore store = new LocalImageAssetStore(Files.createTempDirectory("pinned-multi-image-base"));
        StoredImage personV1 = store.saveIncoming("image-user", "初始人物照", new byte[]{1}, "image/png");
        StoredImage top = store.saveIncoming("image-user", "新上衣", new byte[]{2}, "image/png");
        StoredImage personV2 = store.saveRevision(
                "image-user", personV1.assetId(), "完整换装结果（原裤子不变）", new byte[]{3}, null);
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTaskStatusStore taskStore = new ImageTaskStatusStore();
        ImageInspectionService inspection = mock(ImageInspectionService.class);
        MultiImageEditPlanner planner = new MultiImageEditPlanner(inspection, new ObjectMapper());
        String request = "只把新上衣换到这个模特身上，裤子保持不变";
        when(inspection.inspectWithReferences(any(), anyString())).thenReturn("""
                {"status":"READY","images":[
                  {"index":1,"roles":["PERSON"],"personCount":1,"summary":"完整换装后的男性模特，原裤子保留","confidence":0.99},
                  {"index":2,"roles":["TOP"],"personCount":0,"summary":"新上衣","confidence":0.99}],
                 "targetPersonIndex":1,"sourceImageIndices":[2],
                 "preserve":["FACE","HAIR","BODY","POSE","BACKGROUND","BOTTOM"],
                 "editInstruction":"只更换上衣，保留完整换装底图中的裤子"}
                """);
        MultiImageEditPlanner.Plan plan = planner.plan("image-user", request, List.of(personV2, top));
        assertThat(plan.ready()).isTrue();
        ImageTools tools = new ImageTools(imageService, store, artifacts, ImageInspectionService.unavailable(),
                taskStore, AiTraceLogger.disabled());
        ReflectionTestUtils.invokeMethod(tools, "setMultiImageEditPlanner", planner);

        AgentSessionContext.setOriginalUserRequest(request);
        try {
            tools.createMultiImageRevision(
                    personV1.assetId() + "," + top.assetId(), request);
        } finally {
            AgentSessionContext.clear();
        }

        org.mockito.ArgumentCaptor<List<String>> urls = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(imageService).revise(eq("image-user"), anyString(), urls.capture());
        assertThat(urls.getValue()).containsExactly(store.imageEditReference(personV2), store.imageEditReference(top));
        assertThat(personV2.version()).isEqualTo(2);
        assertThat(taskStore.latest("image-user").orElseThrow().sourceVersion()).isEqualTo(2);
        assertThat(planner.recentBatch("image-user").getFirst().version()).isEqualTo(3);
        artifacts.finish();
    }

    @Test
    void failedMultiImageRetryKeepsEveryReferenceVersion() throws Exception {
        AiImageGenerationService imageService = mock(AiImageGenerationService.class);
        when(imageService.revise(eq("image-user"), anyString(), org.mockito.ArgumentMatchers.<List<String>>any()))
                .thenReturn(AiImageGenerationService.Result.error("provider timeout"))
                .thenReturn(AiImageGenerationService.Result.image(new byte[]{8, 8, 8}));
        LocalImageAssetStore store = new LocalImageAssetStore(Files.createTempDirectory("multi-image-retry-versions"));
        StoredImage person = store.saveIncoming("image-user", "人物底图", new byte[]{1}, "image/png");
        StoredImage top = store.saveIncoming("image-user", "上衣 v1", new byte[]{2}, "image/png");
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTaskStatusStore taskStore = new ImageTaskStatusStore();
        ImageTools tools = new ImageTools(imageService, store, artifacts, ImageInspectionService.unavailable(),
                taskStore, AiTraceLogger.disabled());

        tools.createMultiImageRevision(person.assetId() + "," + top.assetId(), "只替换上衣");
        StoredImage topV2 = store.saveRevision("image-user", top.assetId(), "上衣 v2", new byte[]{9}, null);
        assertThat(topV2.version()).isEqualTo(2);

        ImageTaskStatusStore.ImageTask failed = taskStore.latestFailed("image-user").orElseThrow();
        tools.retryFailedTask(failed);

        org.mockito.ArgumentCaptor<List<String>> urls = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(imageService, times(2)).revise(eq("image-user"), anyString(), urls.capture());
        assertThat(urls.getAllValues().getLast()).containsExactly(
                store.imageEditReference(person), store.imageEditReference(top));
        artifacts.finish();
    }

    @Test
    void acceptsJsonArrayEncodedInsideTheStringToolParameter() throws Exception {
        AiImageGenerationService imageService = mock(AiImageGenerationService.class);
        when(imageService.revise(eq("image-user"), anyString(), org.mockito.ArgumentMatchers.<List<String>>any()))
                .thenReturn(AiImageGenerationService.Result.image(new byte[]{5, 5, 5}));
        LocalImageAssetStore store = new LocalImageAssetStore(Files.createTempDirectory("multi-image-string-array"));
        StoredImage pants = store.saveIncoming("image-user", "裤子图", new byte[]{1}, "image/png");
        StoredImage person = store.saveIncoming("image-user", "人物图", new byte[]{2}, "image/png");
        StoredImage top = store.saveIncoming("image-user", "上衣图", new byte[]{3}, "image/png");
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTools tools = new ImageTools(imageService, store, artifacts, ImageInspectionService.unavailable(),
                new ImageTaskStatusStore(), AiTraceLogger.disabled());

        String result = callback(tools, "create_multi_image_revision").call(
                "{\"imageAssetIds\":\"[\\\"" + pants.assetId() + "\\\",\\\""
                        + person.assetId() + "\\\",\\\"" + top.assetId() + "\\\"]\","
                        + "\"prompt\":\"以第2张图片为人物底图，换上第3张图片中的上衣\"}");

        assertThat(result).contains("多图片编辑任务已提交后台", "执行中");
        org.mockito.ArgumentCaptor<List<String>> urls = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(imageService).revise(eq("image-user"), anyString(), urls.capture());
        assertThat(urls.getValue()).containsExactly(
                store.imageEditReference(person), store.imageEditReference(pants), store.imageEditReference(top));
        assertThat(store.latest("image-user", person.assetId()).orElseThrow().version()).isEqualTo(2);
        artifacts.finish();
    }

    @Test
    void generatedTaskFailsWhenItsResultCannotBePersisted() {
        byte[] png = {7, 8, 9};
        AiImageGenerationService imageService = mock(AiImageGenerationService.class);
        when(imageService.generate(eq("image-user"), anyString())).thenReturn(
                AiImageGenerationService.Result.image(png)
        );
        LocalImageAssetStore store = mock(LocalImageAssetStore.class);
        when(store.saveGenerated(eq("image-user"), anyString(), any(byte[].class), nullable(String.class)))
                .thenThrow(new IllegalStateException("OSS unavailable"));
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTaskStatusStore taskStore = new ImageTaskStatusStore();
        ImageTools tools = new ImageTools(imageService, store, artifacts, ImageInspectionService.unavailable(),
                taskStore, AiTraceLogger.disabled());

        String result = callback(tools, "generate_image")
                .call("{\"prompt\":\"一只在草地上的小狗\"}");
        String taskId = taskStore.latest("image-user").orElseThrow().taskId();

        assertThat(result).contains("图片任务已提交后台", "任务编号", "执行中");
        assertThat(taskStore.find("image-user", taskId)).get()
                .extracting(ImageTaskStatusStore.ImageTask::status, ImageTaskStatusStore.ImageTask::failureSummary)
                .containsExactly(ImageTaskStatusStore.Status.FAILED, "图片生成服务请求失败");
        assertThat(artifacts.finish()).isEmpty();
    }

    @Test
    void revisedTaskFailsWhenNewVersionCannotBeSaved() {
        byte[] revisedPng = {6, 5, 4};
        String assetId = "img_abc123def456";
        StoredImage base = new StoredImage(assetId, 1, Path.of("base.png"), "一只小狗", "",
                Instant.EPOCH, "image/png", "generated", "");
        AiImageGenerationService imageService = mock(AiImageGenerationService.class);
        when(imageService.revise(eq("image-user"), anyString(), eq("https://example.test/base.png")))
                .thenReturn(AiImageGenerationService.Result.image(revisedPng));
        LocalImageAssetStore store = mock(LocalImageAssetStore.class);
        when(store.latest("image-user", assetId)).thenReturn(Optional.of(base));
        when(store.imageEditReference(base)).thenReturn("https://example.test/base.png");
        when(store.saveRevision(eq("image-user"), eq(assetId), anyString(), any(byte[].class), nullable(String.class)))
                .thenThrow(new IllegalStateException("OSS unavailable"));
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTaskStatusStore taskStore = new ImageTaskStatusStore();
        ImageTools tools = new ImageTools(imageService, store, artifacts, ImageInspectionService.unavailable(),
                taskStore, AiTraceLogger.disabled());

        String result = callback(tools, "create_image_revision")
                .call("{\"assetId\":\"" + assetId + "\",\"prompt\":\"把小狗的围巾改成蓝色\"}");
        String taskId = taskStore.latest("image-user").orElseThrow().taskId();

        assertThat(result).contains("图片修改任务已提交后台", "任务编号", "执行中");
        assertThat(taskStore.find("image-user", taskId)).get()
                .extracting(ImageTaskStatusStore.ImageTask::status, ImageTaskStatusStore.ImageTask::failureSummary)
                .containsExactly(ImageTaskStatusStore.Status.FAILED, "图片修改服务请求失败");
        assertThat(artifacts.finish()).isEmpty();
    }

    @Test
    void inspectImageResolvesCurrentAliasWithoutAFailedLookup() {
        StoredImage current = new StoredImage("img_current_real", 2, Path.of("current.png"), "", "",
                Instant.EPOCH, "image/png", "uploaded", "");
        AiImageGenerationService imageService = mock(AiImageGenerationService.class);
        LocalImageAssetStore store = mock(LocalImageAssetStore.class);
        ImageInspectionService inspection = mock(ImageInspectionService.class);
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        when(store.current("image-user")).thenReturn(Optional.of(current));
        when(inspection.inspect(current, "这件上衣是什么颜色")).thenReturn("深灰色上衣");
        ImageTools tools = new ImageTools(imageService, store, artifacts, inspection, AiTraceLogger.disabled());

        String result = tools.inspectImage("img_current", "这件上衣是什么颜色");
        String repeated = tools.inspectImage("img_current", "这件上衣是什么颜色");

        assertThat(result).contains("深灰色上衣")
                .doesNotContain("img_current_real", "版本", "来源", "编号", "元数据");
        assertThat(repeated).contains("深灰色上衣", "本轮已缓存")
                .doesNotContain("img_current_real", "版本", "来源", "编号", "元数据");
        verify(inspection, times(1)).inspect(current, "这件上衣是什么颜色");
        verify(store).annotate("image-user", "img_current_real", 2, "深灰色上衣");
        artifacts.finish();
    }

    @Test
    void refusesConceptGenerationUntilTheRoutePlanAuthorizesIt() throws Exception {
        AiImageGenerationService imageService = mock(AiImageGenerationService.class);
        when(imageService.generate(eq("image-user"), anyString()))
                .thenReturn(AiImageGenerationService.Result.image(new byte[]{1, 2, 3}));
        LocalImageAssetStore store = new LocalImageAssetStore(Files.createTempDirectory("image-gate-assets"));
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("image-user");
        ImageTaskStatusStore taskStore = new ImageTaskStatusStore();
        FashionImageGenerationGate gate = new FashionImageGenerationGate();
        ImageTools tools = new ImageTools(imageService, store, artifacts, ImageInspectionService.unavailable(),
                taskStore, ImageTaskRunner.inline(), ImageTaskCompletionPublisher.noOp(),
                AiTraceLogger.disabled(), gate);

        String denied = callback(tools, "generate_image")
                .call("{\"prompt\":\"白色上衣和黑色裤子的真实穿搭图\"}");

        assertThat(denied).contains("任务计划没有授权通用概念生图");
        assertThat(taskStore.recent("image-user", 8)).isEmpty();
        verify(imageService, times(0)).generate(eq("image-user"), anyString());

        LlmToolRoutePlanner.Plan plan = new LlmToolRoutePlanner.Plan(
                LlmToolRoutePlanner.Decision.ROUTE, java.util.List.of("generate_image"), "",
                "GENERATE_CONCEPT_IMAGE", "GENERATE_CONCEPT_IMAGE", java.util.Set.of(), java.util.List.of(),
                "UNSPECIFIED", "UNSPECIFIED", LlmToolRoutePlanner.Constraints.empty(), java.util.List.of(), true, 1.0);
        AgentSessionContext.setRoutePlan(plan);
        try {
            String allowed = callback(tools, "generate_image")
                    .call("{\"prompt\":\"简洁的夏季穿搭概念图\"}");

            assertThat(allowed).contains("图片任务已提交后台", "执行中");
            verify(imageService).generate(eq("image-user"), anyString());
        } finally {
            AgentSessionContext.clearRoutePlan();
            artifacts.finish();
        }
    }

    private static ToolCallback callback(Object tools, String name) {
        return java.util.Arrays.stream(ToolCallbacks.from(tools))
                .filter(callback -> callback.getToolDefinition().name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static String callbackText(Object tools, String name) throws Exception {
        String encoded = callback(tools, name).call("{}");
        return new ObjectMapper().readTree(encoded).asText();
    }
}
