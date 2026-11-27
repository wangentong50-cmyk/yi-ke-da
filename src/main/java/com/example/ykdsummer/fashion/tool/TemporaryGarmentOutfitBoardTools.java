package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.ai.tool.AiTool;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionDatasetCandidateService;
import com.example.ykdsummer.fashion.application.OutfitBoardComposer;
import com.example.ykdsummer.fashion.application.TemporaryGarmentCutoutPreparationService;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.time.Duration;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

/**
 * Composes the exact short-lived uploaded garment with the selected external
 * candidate. It deliberately does not read the durable/personal outfit store.
 */
@Component
@ConditionalOnBean({FashionDatasetCandidateService.class, LocalImageAssetStore.class})
public class TemporaryGarmentOutfitBoardTools implements AiTool {
    private final TemporaryGarmentReferenceStore references;
    private final LocalImageAssetStore images;
    private final FashionDatasetCandidateService candidates;
    private final ToolArtifactCollector artifacts;
    private final AiTraceLogger trace;
    private final TemporaryGarmentCutoutPreparationService preparation;

    @Autowired
    public TemporaryGarmentOutfitBoardTools(
            TemporaryGarmentReferenceStore references,
            LocalImageAssetStore images,
            ObjectProvider<FashionDatasetCandidateService> candidates,
            ObjectProvider<TemporaryGarmentCutoutPreparationService> preparation,
            ToolArtifactCollector artifacts,
            AiTraceLogger trace
    ) {
        this(references, images, candidates.getIfAvailable(), preparation.getIfAvailable(), artifacts, trace);
    }

    TemporaryGarmentOutfitBoardTools(
            TemporaryGarmentReferenceStore references,
            LocalImageAssetStore images,
            FashionDatasetCandidateService candidates,
            TemporaryGarmentCutoutPreparationService preparation,
            ToolArtifactCollector artifacts,
            AiTraceLogger trace
    ) {
        this.references = references;
        this.images = images;
        this.candidates = candidates;
        this.preparation = preparation;
        this.artifacts = artifacts;
        this.trace = trace;
    }

    TemporaryGarmentOutfitBoardTools(
            TemporaryGarmentReferenceStore references,
            LocalImageAssetStore images,
            FashionDatasetCandidateService candidates,
            ToolArtifactCollector artifacts,
            AiTraceLogger trace
    ) {
        this(references, images, candidates, null, artifacts, trace);
    }

    @Tool(name = "compose_temporary_garment_outfit_board", description =
            "把当前用户一小时内有效的临时上传衣物，与上一轮已选中的外部候选真实图片放在一起展示。"
            + "这是无人物的真实单品拼接板，只读取当前临时图片版本和当前外部候选，不读取个人衣橱推荐状态，"
            + "不调用 Kitty 或通用生图，必须等待白底单品图准备完成；不能拿原图冒充白底图。"
            + "必须在临时衣物识别、外部候选检索和用户选择均成功后调用；"
            + "任一状态缺失、图片过期或候选图片不可用时必须如实返回失败并让用户重新发送/选择。"
            + "若提供候选序号以完成本轮选择，还必须逐字传入内部上下文中的 selectionSessionId。")
    public String composeTemporaryGarmentOutfitBoard(
            @ToolParam(required = false, description = "可选外部候选序号；留空使用用户刚才锁定的候选。")
            Integer candidateOrdinal,
            @ToolParam(required = false, description = "内部临时候选会话 ID；仅提供候选序号时必需。")
            String selectionSessionId
    ) {
        return composeTemporaryGarmentOutfitBoardForSession(candidateOrdinal, selectionSessionId);
    }

    /** Source-compatible helper for tests and non-LLM callers. Live tool calls must provide the session ID. */
    public String composeTemporaryGarmentOutfitBoard(Integer candidateOrdinal) {
        String userId = currentUser();
        String sessionId = userId == null ? "" : references.currentSessionId(userId).orElse("");
        return composeTemporaryGarmentOutfitBoardForSession(candidateOrdinal, sessionId);
    }

    private String composeTemporaryGarmentOutfitBoardForSession(
            Integer candidateOrdinal, String selectionSessionId
    ) {
        String userId = currentUser();
        if (userId == null) return "当前会话身份不可用，暂时不能生成临时搭配板。";
        if (candidates == null) return "外部候选图片服务暂时不可用，未生成虚假搭配图。";
        if (candidateOrdinal != null && (selectionSessionId == null || selectionSessionId.isBlank())) {
            return "候选选择会话标识已失效，请重新展示当前候选图片后再选择。";
        }

        Optional<TemporaryGarmentReferenceStore.Reference> temporary = references.selected(userId, images);
        if (temporary.isEmpty() && candidateOrdinal != null) {
            temporary = references.pendingExternalCandidateAnchor(userId, images);
        }
        if (temporary.isEmpty()) {
            return "当前没有可用的已锁定临时衣物，可能尚未选择或图片已过期；请重新发送图片并选择一件。";
        }
        Optional<TemporaryGarmentReferenceStore.ExternalCandidate> external =
                candidateOrdinal == null
                        ? references.selectedExternalCandidate(userId)
                        : references.selectExternalCandidate(userId, candidateOrdinal, images, selectionSessionId);
        if (external.isEmpty()) {
            return "还没有锁定外部搭配候选，请先从候选图片中选择一件。";
        }
        temporary = references.selected(userId, images);
        if (temporary.isEmpty()) {
            return "临时衣物图片已过期或无法锁定，未生成拼接图；请重新发送图片。";
        }
        String externalAnchor = references.selectedExternalCandidateAnchor(userId).orElse("");
        if (!temporary.get().id().equals(externalAnchor)) {
            return "当前外部候选属于另一张临时图片，不能和这张新图片混用，请重新检索并选择搭配候选。";
        }

        var source = images.find(userId, temporary.get().assetId(), temporary.get().version());
        if (source.isEmpty() || !"uploaded".equalsIgnoreCase(source.get().source())) {
            return "临时衣物图片已过期或无法读取，未生成虚假搭配图，请重新发送图片。";
        }
        if (preparation == null) return "白底单品图准备服务暂时不可用，未生成拼接板。";
        // The reference-image cutout provider commonly completes after the
        // companion search has already returned. Wait long enough for that
        // same workflow to finish before telling the user to restart it.
        var prepared = preparation.awaitReady(userId, temporary.get(), Duration.ofSeconds(60));
        if (prepared.status() == TemporaryGarmentCutoutPreparationService.Status.QUEUED
                || prepared.status() == TemporaryGarmentCutoutPreparationService.Status.PROCESSING) {
            return "白底单品图仍在准备，已保留你选中的候选；准备完成后可直接点击“生成搭配图”继续，不用重新上传图片。";
        }
        if (prepared.status() != TemporaryGarmentCutoutPreparationService.Status.READY
                || prepared.imageBytes() == null) {
            return prepared.message().isBlank() ? "白底单品图尚未准备好，未生成拼接板。" : prepared.message();
        }
        FashionExternalCandidate candidate = candidates
                .findByCandidateCode(external.get().candidateCode()).orElse(null);
        if (candidate == null) {
            return "外部候选图片已过期，未生成虚假搭配图，请重新检索。";
        }
        Optional<byte[]> candidateBytes = candidates.image(candidate);
        if (candidateBytes.isEmpty()) {
            return "外部候选的真实图片暂时不可用，未生成概念图冒充结果，请重新检索。";
        }

        trace.toolCall("compose_temporary_garment_outfit_board",
                "temporaryReference=" + temporary.get().id()
                        + ",candidate=" + candidate.candidateCode()
                        + ",temporaryAsset=prepared_cutout");
        try {
            List<OutfitBoardComposer.Source> sources = new ArrayList<>();
            OutfitBoardComposer.Source temporarySource = new OutfitBoardComposer.Source(
                    temporary.get().category(), prepared.imageBytes());
            OutfitBoardComposer.Source externalSource = new OutfitBoardComposer.Source(
                    candidate.categoryCode(), candidateBytes.get());
            sources.add(temporarySource);
            sources.add(externalSource);

            byte[] board = OutfitBoardComposer.compose(sources, 1);
            String sessionId = references.currentSessionId(userId).orElse("");
            if (!references.markBoardComposed(userId, temporary.get(), sessionId,
                    candidate.candidateCode(), candidate.imageAssetVersion())) {
                return "搭配图虽然已排版，但当前选择状态已变化；为避免把旧图用于试穿，请重新选择候选后再继续。";
            }
            artifacts.add(AiArtifact.transientImage(board,
                    "从临时上传照片提取的白底单品图 + 外部候选真实图片的拼接板"));
            artifacts.recordEvidence(ToolExecutionEvidence.stateChanged(
                    "compose_temporary_garment_outfit_board", "COMPOSED", 1));
            String result = "已把从你照片提取的白底单品图和选中的外部候选真实图片并排展示；拼接时只做缩放排版。";
            trace.toolResult("compose_temporary_garment_outfit_board", result);
            return result;
        } catch (RuntimeException failure) {
            trace.toolFailure("compose_temporary_garment_outfit_board", failure);
            return "临时衣物和外部候选的真实拼接失败，未发送旧的个人方案或概念图，请稍后重试。";
        }
    }

    @Tool(name = "get_temporary_garment_cutout_status", description =
            "只查询当前临时上传衣物白底单品图准备状态，不生成拼接板。"
            + "只能读取当前用户仍有效的一小时临时图片锚点；状态为 READY 才表示白底单品图可用于后续真实拼接。")
    public String getTemporaryGarmentCutoutStatus() {
        String userId = currentUser();
        if (userId == null) return "当前会话身份不可用，暂时不能查询临时图片处理状态。";
        if (preparation == null) return "临时衣物白底准备服务暂时不可用。";
        Optional<TemporaryGarmentReferenceStore.Reference> anchor =
                references.selected(userId, images);
        if (anchor.isEmpty()) {
            String selectedAnchor = references.selectedExternalCandidateAnchor(userId).orElse("");
            anchor = references.find(userId, selectedAnchor, images);
        }
        if (anchor.isEmpty()) {
            return "当前没有仍有效的临时衣物锚点；请重新发送衣物图片后再试。";
        }
        var status = preparation.status(userId, anchor.get());
        if (status.isEmpty()) return "这件临时衣物还没有启动白底图准备。";
        return switch (status.get().status()) {
            case QUEUED, PROCESSING -> "临时衣物白底单品图还在准备中，尚未拼接；完成后你可以让我把它和已选裤子放在一起。";
            case READY -> "临时衣物白底单品图已经准备好，可以继续拼接。";
            case FAILED, EXPIRED -> status.get().message();
        };
    }

    private String currentUser() {
        String userId = artifacts.userId();
        return userId == null || userId.isBlank() || "unknown".equalsIgnoreCase(userId)
                ? null : userId;
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').strip();
    }
}
