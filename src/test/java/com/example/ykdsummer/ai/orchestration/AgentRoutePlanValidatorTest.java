package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.fashion.application.FashionCoreService;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AgentRoutePlanValidatorTest {

    @Test
    void rejectsForeignOrInventedWardrobeItemReference() {
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        LlmToolRoutePlanner.Plan plan = plan(new LlmToolRoutePlanner.Reference(
                "WARDROBE_ITEM", "42", "", 0));

        assertThat(AgentRoutePlanValidator.referencesValid(plan, "user-a", null, null,
                wardrobe, null, ImageAssetMetadataStore.disabled())).isFalse();
        when(wardrobe.ownedWardrobeItem("user-a", 42L)).thenReturn(Optional.of(mock(WardrobeItem.class)));
        assertThat(AgentRoutePlanValidator.referencesValid(plan, "user-a", null, null,
                wardrobe, null, ImageAssetMetadataStore.disabled())).isTrue();
    }

    @Test
    void rejectsUnknownReferenceType() {
        assertThat(AgentRoutePlanValidator.referencesValid(
                plan(new LlmToolRoutePlanner.Reference("INVENTED", "42", "", 0)),
                "user-a", null, null, null, null, ImageAssetMetadataStore.disabled())).isFalse();
    }

    @Test
    void resolvesOnlyCurrentUsersExternalCandidateAndExactAssetVersion() {
        LocalImageAssetStore images = mock(LocalImageAssetStore.class);
        TemporaryGarmentReferenceStore temporary = mock(TemporaryGarmentReferenceStore.class);
        var candidate = new TemporaryGarmentReferenceStore.ExternalCandidate(
                "candidate-4", "短裤", "BOTTOM", "SHORTS", "img_abc", 2, "MATCHED", "");
        when(temporary.pendingExternalCandidates("user-a", images)).thenReturn(List.of(candidate));

        assertThat(AgentRoutePlanValidator.referencesValid(plan(new LlmToolRoutePlanner.Reference(
                "EXTERNAL_CANDIDATE", "candidate-4", "img_abc", 2)),
                "user-a", images, temporary, null, null, ImageAssetMetadataStore.disabled())).isTrue();
        assertThat(AgentRoutePlanValidator.referencesValid(plan(new LlmToolRoutePlanner.Reference(
                "EXTERNAL_CANDIDATE", "candidate-4", "img_other", 2)),
                "user-a", images, temporary, null, null, ImageAssetMetadataStore.disabled())).isFalse();
        assertThat(AgentRoutePlanValidator.referencesValid(plan(new LlmToolRoutePlanner.Reference(
                "EXTERNAL_CANDIDATE", "candidate-4", "img_abc", 1)),
                "user-a", images, temporary, null, null, ImageAssetMetadataStore.disabled())).isFalse();
        assertThat(AgentRoutePlanValidator.referencesValid(plan(new LlmToolRoutePlanner.Reference(
                "EXTERNAL_CANDIDATE", "candidate-4", "img_abc", 2)),
                "user-b", images, temporary, null, null, ImageAssetMetadataStore.disabled())).isFalse();
    }

    @Test
    void currentPhotoSearchRequiresItsOwnSingleGarmentReference() {
        var pants = new LlmToolRoutePlanner.Reference(
                "TEMPORARY_GARMENT", "garment-pants", "img_new", 1);
        var oldTop = new LlmToolRoutePlanner.Reference(
                "TEMPORARY_GARMENT", "garment-old-top", "img_old", 1);
        var turn = new CurrentVisualTurn.State(true, false, List.of(
                new CurrentVisualTurn.Garment("garment-pants", "img_new", 1,
                        "BOTTOM", "黑色长裤")));
        assertThat(AgentRoutePlanValidator.garmentSearchProblem(
                garmentSearch("EXTERNAL_CANDIDATE", pants), List.of(pants), turn))
                .isEqualTo("GARMENT_SEARCH_SOURCE_MISMATCH");
        assertThat(AgentRoutePlanValidator.garmentSearchProblem(
                garmentSearch("TEMPORARY_IMAGE", oldTop), List.of(oldTop), turn))
                .isEqualTo("GARMENT_SEARCH_REFERENCE_NOT_IN_CURRENT_UPLOAD");
        assertThat(AgentRoutePlanValidator.garmentSearchProblem(
                garmentSearch("TEMPORARY_IMAGE", pants), List.of(pants), turn)).isEmpty();
    }

    @Test
    void bindsModelPlannedSearchToTheOnlyVerifiedGarmentFromTheCurrentPhoto() {
        var invented = new LlmToolRoutePlanner.Reference(
                "TEMPORARY_GARMENT", "model-guessed-id", "model-guessed-asset", 7);
        var turn = new CurrentVisualTurn.State(true, false, List.of(
                new CurrentVisualTurn.Garment("verified-shirt", "uploaded-image", 3,
                        "TOP", "蓝色短袖上衣")));
        var original = garmentSearch("TEMPORARY_IMAGE", invented);

        var bound = AgentRoutePlanValidator.bindSoleCurrentUploadGarment(original, turn);

        assertThat(bound.references()).containsExactly(new LlmToolRoutePlanner.Reference(
                "TEMPORARY_GARMENT", "verified-shirt", "uploaded-image", 3));
        assertThat(bound.targetSlot()).isEqualTo("TOP");
        assertThat(bound.selectedTools()).containsExactly("search_temporary_garment_candidates");
        assertThat(AgentRoutePlanValidator.garmentSearchProblem(bound, bound.references(), turn)).isEmpty();
    }

    @Test
    void doesNotAutoBindAnAmbiguousCurrentPhoto() {
        var invented = new LlmToolRoutePlanner.Reference(
                "TEMPORARY_GARMENT", "model-guessed-id", "model-guessed-asset", 7);
        var turn = new CurrentVisualTurn.State(true, false, List.of(
                new CurrentVisualTurn.Garment("shirt", "uploaded-image", 3, "TOP", "上衣"),
                new CurrentVisualTurn.Garment("pants", "uploaded-image", 3, "BOTTOM", "裤子")));
        var original = garmentSearch("TEMPORARY_IMAGE", invented);

        assertThat(AgentRoutePlanValidator.bindSoleCurrentUploadGarment(original, turn)).isSameAs(original);
    }

    private static LlmToolRoutePlanner.Plan garmentSearch(
            String source, LlmToolRoutePlanner.Reference reference) {
        return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of("search_temporary_garment_candidates"), "", "SEARCH_TEMPORARY_GARMENT",
                "SEARCH_TEMPORARY_GARMENT", Set.of(), List.of(reference),
                source, "TOP", LlmToolRoutePlanner.Constraints.empty(),
                List.of(), false, 1.0);
    }

    private static LlmToolRoutePlanner.Plan plan(LlmToolRoutePlanner.Reference reference) {
        return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of(), "", "TEST", "TEST", Set.of(), List.of(reference),
                "UNSPECIFIED", "UNSPECIFIED", LlmToolRoutePlanner.Constraints.empty(),
                List.of(), false, 1.0);
    }
}
