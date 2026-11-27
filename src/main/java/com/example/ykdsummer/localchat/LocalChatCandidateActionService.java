package com.example.ykdsummer.localchat;

import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.fashion.application.FashionExternalSelectionStore;
import com.example.ykdsummer.fashion.application.FashionRecommendationActionStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.application.FashionDatasetCandidateService;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.persistence.FashionSentArtifactBindingRepository.FashionSentArtifactBinding;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Resolves web card clicks directly against user-scoped selection state, without invoking language routing. */
@Service
public class LocalChatCandidateActionService {
    public java.util.Optional<com.example.ykdsummer.bot.service.ILinkReply> restoreNextTemporaryCandidates(String userId) {
        if(temporaryReferences==null||images==null)return java.util.Optional.empty();
        return temporaryReferences.restoreNextBatch(userId,images).flatMap(batch->renderTemporaryCandidateBatch(batch,"已返回下一批看过的候选，保留原照片和搭配方向。"));
    }
    private final FashionRecommendationActionStore recommendations;
    private final FashionSelectedOutfitStore selectedOutfits;
    private final FashionExternalSelectionStore externalRecommendations;
    private final TemporaryGarmentReferenceStore temporaryReferences;
    private final LocalImageAssetStore images;
    private final FashionDatasetCandidateService datasetCandidates;
    @Autowired(required = false)
    private com.example.ykdsummer.fashion.application.FashionExternalOutfitPageStore outfitPages;
    @Autowired(required = false)
    private com.example.ykdsummer.fashion.application.FashionSelectedOutfitService outfitBoards;
    @Autowired(required=false) private com.example.ykdsummer.storefront.StorefrontGarmentTaskStore garmentTasks;

    public String externalOutfitSearchContext(String userId) {
        return selectedOutfits.current(userId).filter(r -> java.util.Set.of("EXTERNAL_SCENARIO","QUOTED_COMPANION").contains(r.mode()))
                .map(r -> "返回数量=" + r.options().size() + "；已有部位条件="
                        + r.options().getFirst().requirements() + "；已展示搭配="
                        + r.options().stream().map(FashionSelectedOutfitStore.Option::summary).toList()).orElse("");
    }

    /** Rebuilds the same options from their exact real garment images, without an LLM or image generator. */
    public java.util.Optional<ILinkReply> restoreExternalOutfitCandidates(String userId) {
        if (outfitPages == null || outfitBoards == null) return java.util.Optional.empty();
        var current = selectedOutfits.current(userId).filter(r -> java.util.Set.of("EXTERNAL_SCENARIO","QUOTED_COMPANION").contains(r.mode())).orElse(null);
        if (current == null) return java.util.Optional.empty();
        var options = outfitPages.find(userId, current.recommendationId());
        if (options.isEmpty()) return java.util.Optional.empty();
        var rendered = outfitBoards.composeTransientAll(options);
        return java.util.Optional.of(new ILinkReply.ImageBatch(rendered.stream().map(b -> b.bytes()).toList(),
                "这批搭配已重新打开，点击“选这套”重新选择。",
                options.stream().map(FashionSelectedOutfitStore.Option::summary).toList(),
                options.stream().map(FashionSelectedOutfitStore.Option::rank).toList(),
                options.stream().map(o -> SelectionAction.externalOutfit(current.recommendationId(),
                        com.example.ykdsummer.fashion.application.FashionExternalOutfitPageStore.optionKey(o), o.rank())).toList()));
    }

    @Autowired
    public LocalChatCandidateActionService(
            FashionRecommendationActionStore recommendations,
            FashionSelectedOutfitStore selectedOutfits,
            FashionExternalSelectionStore externalRecommendations,
            TemporaryGarmentReferenceStore temporaryReferences,
            LocalImageAssetStore images,
            ObjectProvider<FashionDatasetCandidateService> datasetCandidates
    ) {
        this(recommendations, selectedOutfits, externalRecommendations, temporaryReferences, images,
                datasetCandidates.getIfAvailable());
    }

    public LocalChatCandidateActionService(
            FashionRecommendationActionStore recommendations,
            FashionSelectedOutfitStore selectedOutfits,
            FashionExternalSelectionStore externalRecommendations,
            TemporaryGarmentReferenceStore temporaryReferences,
            LocalImageAssetStore images
    ) {
        this(recommendations, selectedOutfits, externalRecommendations, temporaryReferences, images,
                (FashionDatasetCandidateService) null);
    }

    LocalChatCandidateActionService(
            FashionRecommendationActionStore recommendations,
            FashionSelectedOutfitStore selectedOutfits,
            FashionExternalSelectionStore externalRecommendations,
            TemporaryGarmentReferenceStore temporaryReferences,
            LocalImageAssetStore images,
            FashionDatasetCandidateService datasetCandidates
    ) {
        this.recommendations = recommendations;
        this.selectedOutfits = selectedOutfits;
        this.externalRecommendations = externalRecommendations;
        this.temporaryReferences = temporaryReferences;
        this.images = images;
        this.datasetCandidates = datasetCandidates;
    }

    public Result select(String userId, SelectionAction action) {
        if (userId == null || userId.isBlank() || action == null) return Result.rejected();
        return switch (action.type()) {
            case "PERSONAL_OUTFIT" -> selectPersonalOutfit(userId, action);
            case "EXTERNAL_OUTFIT" -> selectExternalOutfit(userId, action);
            case "EXTERNAL_COMPANION" -> selectExternalCompanion(userId, action);
            case "CATALOG_CANDIDATE" -> selectCatalogCandidate(userId, action);
            case "TEMPORARY_EXTERNAL_CANDIDATE" -> selectTemporaryExternal(userId, action);
            case "TEMPORARY_IMAGE_CANDIDATE" -> selectTemporaryImage(userId, action);
            default -> Result.rejected();
        };
    }

    /** Confirms a candidate is still selected before offering the next workflow transition. */
    public boolean hasSelectedCandidate(String userId) {
        if (userId == null || userId.isBlank()) return false;
        boolean personal = selectedOutfits.current(userId)
                .map(FashionSelectedOutfitStore.Recommendation::selectedRank).filter(java.util.Objects::nonNull)
                .isPresent();
        boolean external = externalRecommendations.currentRecommendation(userId)
                .map(FashionExternalSelectionStore.Recommendation::selectedRank).filter(java.util.Objects::nonNull)
                .isPresent();
        return personal || external || temporaryReferences.selectedExternalCandidate(userId).isPresent()
                || temporaryReferences.selected(userId, images).isPresent();
    }

    private Result selectExternalOutfit(String userId, SelectionAction action) {
        if (outfitPages == null || blank(action.recommendationId()) || blank(action.optionId()) || action.ordinal() < 1) {
            return Result.rejected();
        }
        var options = outfitPages.find(userId, action.recommendationId());
        var option = options.stream().filter(o -> o.rank() == action.ordinal()
                && com.example.ykdsummer.fashion.application.FashionExternalOutfitPageStore.optionKey(o).equals(action.optionId())).findFirst().orElse(null);
        if (option == null) return Result.stale();
        if(garmentTasks!=null){garmentTasks.bindRecommendation(action.recommendationId(),option);com.example.ykdsummer.ai.orchestration.GarmentTaskContext.verify(option);}
        if (option.garments().size() < 2 || option.garments().stream()
                .anyMatch(g -> images.find(g.assetOwner(), g.assetId(), g.assetVersion()).isEmpty())) {
            return Result.stale();
        }
        var current = selectedOutfits.current(userId).orElse(null);
        if (current == null || !current.recommendationId().equals(action.recommendationId())
                || current.options().stream().noneMatch(o -> o.rank() == action.ordinal()
                    && com.example.ykdsummer.fashion.application.FashionExternalOutfitPageStore.optionKey(o).equals(action.optionId()))) {
            selectedOutfits.open(userId, action.recommendationId(), "EXTERNAL_SCENARIO", options);
        }
        if (selectedOutfits.select(userId, action.recommendationId(), option.rank()).isEmpty()) return Result.stale();
        temporaryReferences.clearActiveSelection(userId);
        externalRecommendations.clear(userId);
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("OUTFIT_SELECTION_CONFIRMED",
                java.util.Map.of("recommendationId", action.recommendationId(), "rank", option.rank(),
                        "garments", option.garments().size(), "source", "EXTERNAL_CANDIDATE"));
        return Result.accepted("已选中第 " + option.rank() + " 套：" + option.summary() + "。可以继续试穿或调整。");
    }

    private Result selectPersonalOutfit(String userId, SelectionAction action) {
        if (blank(action.recommendationId()) || blank(action.optionId())) return Result.rejected();
        FashionSelectedOutfitStore.Recommendation current = selectedOutfits.current(userId).orElse(null);
        if (current == null || !current.recommendationId().equals(action.recommendationId())) {
            return Result.stale();
        }
        FashionRecommendationActionStore.Selection selected = recommendations
                .selectOption(userId, action.recommendationId(), action.optionId()).orElse(null);
        if (selected == null) return Result.stale();
        if (selectedOutfits.select(userId, action.recommendationId(), selected.rank()).isEmpty()) {
            return Result.stale();
        }
        return Result.accepted("已选中第 " + selected.rank() + " 套：" + selected.summary()
                + "。搭配已锁定；你可以继续调整，或进入试穿。");
    }

    private Result selectExternalCompanion(String userId, SelectionAction action) {
        if (blank(action.recommendationId()) || blank(action.candidateId()) || action.ordinal() < 1) {
            return Result.rejected();
        }
        FashionExternalSelectionStore.Selection selected = externalRecommendations
                .selectOption(userId, action.recommendationId(), action.candidateId()).orElse(null);
        if (selected == null) return Result.stale();
        return Result.accepted("已选中第 " + selected.rank() + " 件搭配候选。你可以继续看搭配板或发起试穿。");
    }

    private Result selectCatalogCandidate(String userId, SelectionAction action) {
        if (datasetCandidates == null || blank(action.recommendationId()) || blank(action.candidateId())
                || action.ordinal() < 1) return Result.rejected();
        FashionExternalSelectionStore.Selection selected = externalRecommendations
                .selectOption(userId, action.recommendationId(), action.candidateId()).orElse(null);
        if (selected == null || selected.rank() != action.ordinal()) return Result.stale();
        FashionExternalCandidate candidate = datasetCandidates.findByCandidateCode(action.candidateId()).orElse(null);
        if (candidate == null) return Result.stale();
        Instant now = Instant.now();
        FashionSentArtifactBinding binding = new FashionSentArtifactBinding(
                "EXTERNAL_CANDIDATE", candidate.candidateCode(), candidate.sourceLookCode(),
                candidate.sourceLookId(), candidate.sourceItemIndex(), candidate.imageSha256(),
                candidate.imageAssetId(), candidate.imageAssetVersion(), selected.rank(), now,
                now.plus(Duration.ofMinutes(30)));
        if (!externalRecommendations.anchorSelectedOption(
                userId, action.recommendationId(), candidate.candidateCode(), binding)) return Result.stale();
        return Result.accepted("已选中“" + candidate.displayName()
                + "”。它已成为当前搭配锚点；可以继续找互补单品、换一批或反馈喜好。",
                List.of(new QuickAction("FIND_COMPANION", "找互补单品"),
                        new QuickAction("MORE_OPTIONS", "换一批"),
                        new QuickAction("LIKE", "喜欢这类"),
                        new QuickAction("DISLIKE", "不喜欢这类")));
    }

    private Result selectTemporaryExternal(String userId, SelectionAction action) {
        if (blank(action.selectionSessionId()) || blank(action.candidateId()) || action.ordinal() < 1) {
            return Result.rejected();
        }
        if (!temporaryReferences.currentSessionId(userId).filter(action.selectionSessionId()::equals).isPresent()) {
            return Result.stale();
        }
        List<TemporaryGarmentReferenceStore.ExternalCandidate> candidates =
                temporaryReferences.pendingExternalCandidates(userId, images);
        if (action.ordinal() > candidates.size()
                || !candidates.get(action.ordinal() - 1).candidateCode().equals(action.candidateId())) {
            var selected = temporaryReferences.selectedExternalCandidate(userId).orElse(null);
            if (selected == null || !selected.candidateCode().equals(action.candidateId())
                    || temporaryReferences.selectedExternalCandidateOrdinal(userId).orElse(-1) != action.ordinal()) {
                return Result.stale();
            }
            return Result.accepted("已选中这件搭配候选：" + selected.displayName()
                    + "。先生成并查看搭配图，再决定是否试穿。", temporaryCandidateActions());
        }
        TemporaryGarmentReferenceStore.ExternalCandidate selected = temporaryReferences
                .selectExternalCandidate(userId, action.ordinal(), images, action.selectionSessionId()).orElse(null);
        if (selected == null || !selected.candidateCode().equals(action.candidateId())) return Result.stale();
        return Result.accepted("已选中这件搭配候选：" + selected.displayName()
                + "。先生成并查看搭配图，再决定是否试穿。", temporaryCandidateActions());
    }

    private static List<QuickAction> temporaryCandidateActions() {
        return List.of(new QuickAction("MAKE_BOARD", "看搭配效果"),
                new QuickAction("BACK_TO_CANDIDATES", "返回这套候选"),
                new QuickAction("MORE_OPTIONS", "换一批"),
                new QuickAction("LIKE", "喜欢这套"),
                new QuickAction("DISLIKE", "不喜欢这套"));
    }

    public boolean selectedTemporaryOutfit(String userId) {
        return userId != null && temporaryReferences.selectedExternalCandidate(userId).isPresent();
    }

    public boolean selectedTemporaryBoardReady(String userId) {
        return userId != null && temporaryReferences.boardReadyForCurrentSelection(userId, images);
    }

    public java.util.Optional<String> selectedTemporaryOutfitIdentity(String userId) {
        return userId == null ? java.util.Optional.empty()
                : temporaryReferences.selectedOutfitIdentity(userId, images);
    }

    public java.util.Set<String> seenTemporaryCandidateCodes(String userId, String anchorReferenceId) {
        return temporaryReferences.seenCandidateCodes(userId, anchorReferenceId);
    }

    public boolean hasPreviousTemporaryBatch(String userId) {
        return userId != null && temporaryReferences.hasPreviousBatch(userId, images);
    }

    public boolean hasCurrentTemporaryBatch(String userId) {
        return userId != null && temporaryReferences != null && images != null
                && temporaryReferences.currentExternalBatch(userId, images).isPresent();
    }

    public boolean recordTemporarySessionLike(String userId) {
        return temporaryReferences.recordSelectedSessionFeedback(userId, "POSITIVE");
    }

    public boolean recordTemporarySessionDislike(String userId) {
        return temporaryReferences.recordSelectedSessionFeedback(userId, "NEGATIVE");
    }

    /** Replays the last exact temporary candidate page as selectable cards; it does not call the LLM. */
    public java.util.Optional<ILinkReply> restoreTemporaryCandidates(String userId) {
        return restoreTemporaryCandidates(userId,false);
    }
    public java.util.Optional<ILinkReply> restoreTemporaryCandidates(String userId,boolean keepSelection) {
        if (datasetCandidates == null || userId == null || userId.isBlank()) return java.util.Optional.empty();
        TemporaryGarmentReferenceStore.ExternalCandidateSession batch = temporaryReferences
                .restoreSelectedBatch(userId, images,keepSelection).orElse(null);
        if (batch != null) return renderTemporaryCandidateBatch(batch,
                "已返回这套搭配对应的候选，可以重新选择；也可以换一批。");
        return restoreCurrentExternalCandidates(userId);
    }

    /** Replays the exact external recommendation currently bound to the selected outfit. */
    private java.util.Optional<ILinkReply> restoreCurrentExternalCandidates(String userId) {
        FashionExternalSelectionStore.Recommendation recommendation = externalRecommendations
                .currentRecommendation(userId).orElse(null);
        if (datasetCandidates == null || recommendation == null) return java.util.Optional.empty();
        boolean companion = externalRecommendations.currentAnchor(userId).isPresent()
                && !recommendation.anchorCandidateCode().isBlank();
        List<byte[]> candidateImages = new java.util.ArrayList<>();
        List<String> descriptions = new java.util.ArrayList<>();
        List<Integer> ranks = new java.util.ArrayList<>();
        List<SelectionAction> actions = new java.util.ArrayList<>();
        for (FashionExternalSelectionStore.RecommendationOption option : recommendation.options()) {
            FashionExternalCandidate candidate = datasetCandidates.findByCandidateCode(option.candidateCode())
                    .orElse(null);
            if (candidate == null) continue;
            byte[] bytes = datasetCandidates.image(candidate).orElse(null);
            if (bytes == null || bytes.length == 0) continue;
            candidateImages.add(bytes);
            descriptions.add(candidate.displayName());
            ranks.add(option.rank());
            actions.add(companion
                    ? SelectionAction.externalCompanion(recommendation.recommendationId(),
                            candidate.candidateCode(), option.rank())
                    : SelectionAction.catalogCandidate(recommendation.recommendationId(),
                            candidate.candidateCode(), option.rank()));
        }
        if (candidateImages.isEmpty()) return java.util.Optional.empty();
        return java.util.Optional.of(new ILinkReply.ImageBatch(candidateImages,
                "已返回生成这套搭配时的原始候选，可以重新选择；也可以换一批。",
                descriptions, ranks, actions));
    }

    /** Returns the previous displayed page from short-lived session history, without invoking the agent. */
    public java.util.Optional<ILinkReply> restorePreviousTemporaryCandidates(String userId) {
        if (datasetCandidates == null || userId == null || userId.isBlank()) return java.util.Optional.empty();
        TemporaryGarmentReferenceStore.ExternalCandidateSession batch = temporaryReferences
                .restorePreviousBatch(userId, images).orElse(null);
        return renderTemporaryCandidateBatch(batch, "已返回上一批候选，可以重新选择；也可以继续换一批。");
    }

    private java.util.Optional<ILinkReply> renderTemporaryCandidateBatch(
            TemporaryGarmentReferenceStore.ExternalCandidateSession batch, String message) {
        if (batch == null) return java.util.Optional.empty();
        List<byte[]> candidateImages = new java.util.ArrayList<>();
        List<String> descriptions = new java.util.ArrayList<>();
        List<Integer> ranks = new java.util.ArrayList<>();
        List<SelectionAction> actions = new java.util.ArrayList<>();
        for (TemporaryGarmentReferenceStore.ExternalCandidate saved : batch.candidates()) {
            FashionExternalCandidate candidate = datasetCandidates.findByCandidateCode(saved.candidateCode())
                    .filter(value -> value.imageAssetId().equals(saved.imageAssetId())
                            && value.imageAssetVersion() == saved.imageAssetVersion()).orElse(null);
            if (candidate == null) continue;
            byte[] bytes = datasetCandidates.image(candidate).orElse(null);
            if (bytes == null || bytes.length == 0) continue;
            int rank = descriptions.size() + 1;
            candidateImages.add(bytes);
            descriptions.add(saved.displayName());
            ranks.add(rank);
            actions.add(SelectionAction.temporaryExternalCandidate(batch.sessionId(),
                    saved.candidateCode(), rank));
        }
        if (candidateImages.isEmpty()) return java.util.Optional.empty();
        return java.util.Optional.of(new ILinkReply.ImageBatch(candidateImages,
                message, descriptions, ranks, actions));
    }

    private Result selectTemporaryImage(String userId, SelectionAction action) {
        if (blank(action.selectionSessionId()) || blank(action.candidateId()) || action.ordinal() < 1) {
            return Result.rejected();
        }
        TemporaryGarmentReferenceStore.Reference selected = temporaryReferences.selectPendingById(
                userId, action.candidateId(), images, action.selectionSessionId()).orElse(null);
        if (selected == null) return Result.stale();
        return Result.accepted("已选中这件衣物：" + selected.description() + "，会按它继续处理。");
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }

    public record Result(boolean accepted, String text, List<QuickAction> nextActions) {
        private static Result accepted(String text) {
            return new Result(true, text, List.of(
                    new QuickAction("MAKE_BOARD", "看搭配效果"),
                    new QuickAction("BACK_TO_CANDIDATES", "重新选一件"),
                    new QuickAction("MORE_OPTIONS", "换一批"),
                    new QuickAction("LIKE", "喜欢这套"),
                    new QuickAction("DISLIKE", "不喜欢这套")));
        }
        private static Result accepted(String text, List<QuickAction> actions) {
            return new Result(true, text, actions == null ? List.of() : List.copyOf(actions));
        }
        private static Result rejected() { return new Result(false, "操作参数无效，请重新选择候选。", List.of()); }
        private static Result stale() { return new Result(false, "这组候选已变化或过期，请重新生成候选后再选。", List.of()); }
    }

    public record QuickAction(String id, String label) { }
}
