package com.example.ykdsummer.fashion.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitService;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FashionSelectedOutfitToolsTest {
    @TempDir
    Path tempDir;

    @AfterEach
    void clearContext() {
        AgentSessionContext.clear();
    }

    @Test
    void wrongPersonalSelectionToolAutomaticallyLocksTemporaryExternalCandidate() throws Exception {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        TemporaryGarmentReferenceStore.Reference anchor = temporaryReference(references, images, "user-1", 1);
        references.rememberExternalCandidates("user-1", anchor.id(), "COMPANION",
                "BOTTOM", "找裤子", "", List.of(externalCandidate(), externalCandidateTwo()));

        FashionSelectedOutfitStore selections = mock(FashionSelectedOutfitStore.class);
        FashionSelectedOutfitService boards = mock(FashionSelectedOutfitService.class);
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("user-1");
        FashionSelectedOutfitTools tools = tools(selections, boards, artifacts, references, images);
        AgentSessionContext.set("user-1", "session", "第二个");

        String response = tools.selectCurrentOutfit(2);

        assertThat(response).contains("已记住你选择的第2个外部候选", "黑色长裤");
        assertThat(references.selectedExternalCandidate("user-1"))
                .get().extracting(TemporaryGarmentReferenceStore.ExternalCandidate::displayName)
                .isEqualTo("黑色长裤");
        verifyNoInteractions(selections);
        verifyNoInteractions(boards);
        artifacts.finish();
    }

    @Test
    void temporaryMixedStateCannotUseTheOldPersonalBoard() throws Exception {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        TemporaryGarmentReferenceStore.Reference anchor = temporaryReference(references, images, "user-1", 1);
        references.rememberExternalCandidates("user-1", anchor.id(), "COMPANION",
                "BOTTOM", "找裤子", "", List.of(externalCandidate()));
        references.selectExternalCandidate("user-1", 1, images);

        FashionSelectedOutfitStore selections = mock(FashionSelectedOutfitStore.class);
        FashionSelectedOutfitService boards = mock(FashionSelectedOutfitService.class);
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("user-1");
        FashionSelectedOutfitTools tools = tools(selections, boards, artifacts, references, images);
        AgentSessionContext.set("user-1", "session", "把刚才的上衣和裤子放一起看看");

        String response = tools.showSelectedOutfitBoard(null);

        assertThat(response).contains("临时上传衣物和外部候选", "临时搭配板工具");
        verifyNoInteractions(selections);
        verifyNoInteractions(boards);
        artifacts.finish();
    }

    @Test
    void pendingTemporaryCandidatesCannotUseTheOldPersonalBoard() throws Exception {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        LocalImageAssetStore.StoredImage firstImage =
                images.saveIncoming("user-1", "pending-first", new byte[]{1, 2, 3}, "image/png");
        LocalImageAssetStore.StoredImage secondImage =
                images.saveIncoming("user-1", "pending-second", new byte[]{4, 5, 6}, "image/png");
        TemporaryGarmentReferenceStore.Reference first =
                references.remember("user-1", result(firstImage, "黑色上衣")).getFirst();
        TemporaryGarmentReferenceStore.Reference second =
                references.remember("user-1", result(secondImage, "白色上衣")).getFirst();
        references.rememberPendingChoice("user-1", List.of(first.id(), second.id()));

        FashionSelectedOutfitStore selections = mock(FashionSelectedOutfitStore.class);
        FashionSelectedOutfitService boards = mock(FashionSelectedOutfitService.class);
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("user-1");
        FashionSelectedOutfitTools tools = tools(
                selections, boards, artifacts, references, images);
        AgentSessionContext.set("user-1", "session", "把刚才的候选放一起看看");

        String response = tools.showSelectedOutfitBoard(null);

        assertThat(response).contains("临时上传衣物和外部候选", "临时搭配板工具");
        assertThat(references.selectionState("user-1", images))
                .isEqualTo(TemporaryGarmentReferenceStore.SelectionState.WAITING_FOR_SELECTION);
        verifyNoInteractions(selections);
        verifyNoInteractions(boards);
        assertThat(first).isNotNull();
        artifacts.finish();
    }

    @Test
    void explicitPersonalWardrobeRequestStillReachesThePersonalStore() throws Exception {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        TemporaryGarmentReferenceStore.Reference anchor = temporaryReference(references, images, "user-1", 1);
        references.rememberExternalCandidates("user-1", anchor.id(), "COMPANION",
                "BOTTOM", "找裤子", "", List.of(externalCandidate()));
        references.selectExternalCandidate("user-1", 1, images);

        FashionSelectedOutfitStore selections = mock(FashionSelectedOutfitStore.class);
        FashionSelectedOutfitService boards = mock(FashionSelectedOutfitService.class);
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("user-1");
        FashionSelectedOutfitTools tools = tools(selections, boards, artifacts, references, images);
        AgentSessionContext.set("user-1", "session", "看看我的衣橱推荐");
        AgentSessionContext.setRoutePlan(new LlmToolRoutePlanner.Plan(
                LlmToolRoutePlanner.Decision.ROUTE, List.of("show_selected_outfit_board"), "",
                "SELECT_OUTFIT", "SHOW_BOARD", Set.of(), List.of(), "PERSONAL_WARDROBE",
                "UNSPECIFIED", new LlmToolRoutePlanner.Constraints("", Set.of(), Set.of()),
                List.of(), false, 1.0));

        String response = tools.showSelectedOutfitBoard(null);

        assertThat(response).contains("没有可展示");
        verify(selections).current("user-1");
        verifyNoInteractions(boards);
        artifacts.finish();
    }

    private FashionSelectedOutfitTools tools(
            FashionSelectedOutfitStore selections,
            FashionSelectedOutfitService boards,
            ToolArtifactCollector artifacts,
            TemporaryGarmentReferenceStore references,
            LocalImageAssetStore images
    ) {
        FashionSelectedOutfitTools tools = new FashionSelectedOutfitTools(
                selections, boards, artifacts, AiTraceLogger.disabled());
        tools.setTemporaryGarmentReferences(references);
        tools.setImageStore(images);
        return tools;
    }

    private static TemporaryGarmentReferenceStore.Reference temporaryReference(
            TemporaryGarmentReferenceStore references,
            LocalImageAssetStore images,
            String userId,
            int index
    ) throws Exception {
        LocalImageAssetStore.StoredImage first =
                images.saveIncoming(userId, "upload-" + index, new byte[]{(byte) index, 2, 3}, "image/png");
        LocalImageAssetStore.StoredImage second =
                images.saveIncoming(userId, "upload-" + index + "-second", new byte[]{(byte) (index + 10), 2, 3},
                        "image/png");
        var firstReference = references.remember(userId, result(first, "黑色上衣")).getFirst();
        var secondReference = references.remember(userId, result(second, "白色上衣")).getFirst();
        references.rememberPendingChoice(userId, List.of(firstReference.id(), secondReference.id()));
        return references.selectPending(userId, 1, images).orElseThrow();
    }

    private static TemporaryGarmentImageAnalyzer.Result result(
            LocalImageAssetStore.StoredImage image, String description
    ) {
        return new TemporaryGarmentImageAnalyzer.Result(
                TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
                TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                OpaqueUserKey.from("user-1"), "turn",
                image.assetId(), image.version(), image.contentHash(), description,
                List.of(new TemporaryGarmentImageAnalyzer.Garment(
                        "garment-1", "TOP", "BLACK", "SOLID",
                        description, "上半身", new java.math.BigDecimal("0.95"))));
    }

    private static TemporaryGarmentReferenceStore.ExternalCandidate externalCandidate() {
        return new TemporaryGarmentReferenceStore.ExternalCandidate(
                "DATASET-1", "蓝色长裤", "BOTTOM", "TROUSERS",
                "dataset-1", 1, "EXACT", "ACCEPTED");
    }

    private static TemporaryGarmentReferenceStore.ExternalCandidate externalCandidateTwo() {
        return new TemporaryGarmentReferenceStore.ExternalCandidate(
                "DATASET-2", "黑色长裤", "BOTTOM", "TROUSERS",
                "dataset-2", 1, "EXACT", "ACCEPTED");
    }
}
