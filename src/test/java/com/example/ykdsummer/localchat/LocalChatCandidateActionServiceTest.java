package com.example.ykdsummer.localchat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class LocalChatCandidateActionServiceTest {

    @Test
    void typedExternalCandidateClickSelectsTheExactCandidateWithoutSubmittingText() {
        FashionRecommendationActionStore personal = mock(FashionRecommendationActionStore.class);
        FashionSelectedOutfitStore outfits = mock(FashionSelectedOutfitStore.class);
        FashionExternalSelectionStore external = mock(FashionExternalSelectionStore.class);
        TemporaryGarmentReferenceStore temporary = mock(TemporaryGarmentReferenceStore.class);
        LocalImageAssetStore images = mock(LocalImageAssetStore.class);
        when(external.selectOption("local-web:user", "recommendation-7", "candidate-4"))
                .thenReturn(Optional.of(new FashionExternalSelectionStore.Selection(
                        "recommendation-7", 4, "candidate-4")));
        LocalChatCandidateActionService service = new LocalChatCandidateActionService(
                personal, outfits, external, temporary, images);

        LocalChatCandidateActionService.Result result = service.select("local-web:user",
                SelectionAction.externalCompanion("recommendation-7", "candidate-4", 4));

        assertThat(result.accepted()).isTrue();
        assertThat(result.text()).contains("第 4 件搭配候选").doesNotContain("candidate-4");
        verify(personal, never()).selectOption("local-web:user", "recommendation-7", "candidate-4");
        verify(outfits, never()).select("local-web:user", "recommendation-7", 4);
        verify(external).selectOption("local-web:user", "recommendation-7", "candidate-4");
    }

    @Test
    void staleTypedActionIsRejectedAndDoesNotFallBackToNaturalLanguageRouting() {
        LocalChatCandidateActionService service = new LocalChatCandidateActionService(
                mock(FashionRecommendationActionStore.class), mock(FashionSelectedOutfitStore.class),
                mock(FashionExternalSelectionStore.class), mock(TemporaryGarmentReferenceStore.class),
                mock(LocalImageAssetStore.class));

        LocalChatCandidateActionService.Result result = service.select("local-web:user",
                new SelectionAction("UNRECOGNIZED", "", "", "", "", 1));

        assertThat(result.accepted()).isFalse();
        assertThat(result.text()).contains("参数无效");
    }

    @Test
    void temporaryCandidateSelectionOffersBoardAndRecoveryActionsButNeverTryOnBeforeBoard() {
        String userId = "local-web:temporary";
        TemporaryGarmentReferenceStore temporary = mock(TemporaryGarmentReferenceStore.class);
        var candidate = new TemporaryGarmentReferenceStore.ExternalCandidate(
                "pants-1", "炭灰色长裤", "BOTTOM", "CASUAL_PANTS", "CHARCOAL", "LOOSE", "SOLID",
                List.of(), "pants-asset", 1, "EXACT", "ACCEPTED");
        when(temporary.currentSessionId(userId)).thenReturn(Optional.of("session-1"));
        when(temporary.pendingExternalCandidates(userId, null)).thenReturn(List.of(candidate));
        when(temporary.selectExternalCandidate(userId, 1, null, "session-1")).thenReturn(Optional.of(candidate));
        LocalChatCandidateActionService service = new LocalChatCandidateActionService(
                mock(FashionRecommendationActionStore.class), mock(FashionSelectedOutfitStore.class),
                mock(FashionExternalSelectionStore.class), temporary, null);

        var result = service.select(userId,
                SelectionAction.temporaryExternalCandidate("session-1", "pants-1", 1));

        assertThat(result.accepted()).isTrue();
        assertThat(result.nextActions()).extracting(LocalChatCandidateActionService.QuickAction::id)
                .contains("MAKE_BOARD", "BACK_TO_CANDIDATES", "MORE_OPTIONS", "DISLIKE")
                .doesNotContain("TRY_ON", "TRY_ON_PHOTO");
    }

    @Test
    void catalogCandidateClickLocksExactCandidateAsTheNextOutfitAnchor() {
        String userId = "local-web:catalog-click";
        String candidateCode = "dataset-top-21";
        FashionExternalSelectionStore external = new FashionExternalSelectionStore();
        external.openRecommendation(userId, "catalog-rec-1", "", List.of(
                new FashionExternalSelectionStore.RecommendationOption(1, candidateCode)));
        FashionDatasetCandidateService dataset = mock(FashionDatasetCandidateService.class);
        FashionExternalCandidate candidate = new FashionExternalCandidate(
                candidateCode, "米白色针织上衣", "TOP", "KNIT_TOP", "UNISEX", "BEIGE",
                List.of(), List.of("CASUAL"), List.of("SPRING"), List.of("DAILY"), "REGULAR",
                "SOLID", 1, "look-21", 21L, 2, 0.91, "asset-top-21", 1, "image/png", "", "e".repeat(64));
        when(dataset.findByCandidateCode(candidateCode)).thenReturn(Optional.of(candidate));
        LocalChatCandidateActionService service = new LocalChatCandidateActionService(
                mock(FashionRecommendationActionStore.class), mock(FashionSelectedOutfitStore.class), external,
                mock(TemporaryGarmentReferenceStore.class), mock(LocalImageAssetStore.class), dataset);

        LocalChatCandidateActionService.Result result = service.select(userId,
                SelectionAction.catalogCandidate("catalog-rec-1", candidateCode, 1));

        assertThat(result.accepted()).isTrue();
        assertThat(result.nextActions()).extracting(LocalChatCandidateActionService.QuickAction::id)
                .contains("FIND_COMPANION", "LIKE", "DISLIKE").doesNotContain("TRY_ON", "MAKE_BOARD");
        assertThat(external.currentAnchor(userId).orElseThrow().candidateCode()).isEqualTo(candidateCode);
        assertThat(external.currentRecommendation(userId).orElseThrow().selectedRank()).isEqualTo(1);
    }

    @Test
    void returnsOriginalExternalCompanionCandidatesAfterTheBoard() {
        String userId = "local-web:external-board";
        String candidateCode = "dataset-top-21";
        FashionExternalSelectionStore external = new FashionExternalSelectionStore();
        external.selectAnchor(userId, new FashionSentArtifactBinding("EXTERNAL_CANDIDATE", "anchor-pants",
                "look-anchor", 1L, 1, "a".repeat(64), "anchor-asset", 1, 1,
                Instant.now(), Instant.now().plusSeconds(1800)));
        external.openRecommendation(userId, "rec-original", "anchor-pants", List.of(
                new FashionExternalSelectionStore.RecommendationOption(1, candidateCode)));
        assertThat(external.selectOption(userId, "rec-original", candidateCode)).isPresent();
        FashionExternalCandidate candidate = new FashionExternalCandidate(candidateCode, "米白色针织上衣", "TOP",
                "KNIT_TOP", "UNISEX", "BEIGE", List.of(), List.of("CASUAL"), List.of("SPRING"),
                List.of("DAILY"), "REGULAR", "SOLID", 1, "look-21", 21L, 2, .91,
                "asset-top-21", 1, "image/png", "", "e".repeat(64));
        FashionDatasetCandidateService dataset = mock(FashionDatasetCandidateService.class);
        when(dataset.findByCandidateCode(candidateCode)).thenReturn(Optional.of(candidate));
        when(dataset.image(candidate)).thenReturn(Optional.of(new byte[]{1, 2, 3}));
        LocalChatCandidateActionService service = new LocalChatCandidateActionService(
                mock(FashionRecommendationActionStore.class), mock(FashionSelectedOutfitStore.class), external,
                mock(TemporaryGarmentReferenceStore.class), mock(LocalImageAssetStore.class), dataset);

        ILinkReply restored = service.restoreTemporaryCandidates(userId).orElseThrow();

        assertThat(restored).isInstanceOf(ILinkReply.ImageBatch.class);
        ILinkReply.ImageBatch batch = (ILinkReply.ImageBatch) restored;
        assertThat(batch.imageDescriptions()).containsExactly("米白色针织上衣");
        assertThat(batch.selectionActions().getFirst().type()).isEqualTo("EXTERNAL_COMPANION");
        assertThat(batch.selectionActions().getFirst().recommendationId()).isEqualTo("rec-original");
    }
}
