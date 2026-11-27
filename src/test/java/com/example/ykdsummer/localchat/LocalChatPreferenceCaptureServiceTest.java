package com.example.ykdsummer.localchat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.fashion.application.FashionCoreService;
import com.example.ykdsummer.fashion.application.FashionDatasetCandidateService;
import com.example.ykdsummer.fashion.application.FashionExternalSelectionStore;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionPreferenceUpdate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

class LocalChatPreferenceCaptureServiceTest {
    @Test
    void recordsOnlyCatalogAttributesOfTheClickedCandidateAsLowWeightFeedback() {
        TemporaryGarmentReferenceStore references = mock(TemporaryGarmentReferenceStore.class);
        ObjectProvider<FashionCoreService> provider = mock(ObjectProvider.class);
        FashionCoreService core = mock(FashionCoreService.class);
        when(provider.getIfAvailable()).thenReturn(core);
        when(references.selectedExternalCandidate("local-web:visitor")).thenReturn(Optional.of(
                new TemporaryGarmentReferenceStore.ExternalCandidate("candidate-1", "黑色牛仔裤",
                        "BOTTOM", "JEANS", "BLACK", "RELAXED", "SOLID", List.of("CASUAL"),
                        "asset-1", 1, "EXACT", "ACCEPTED")));
        when(core.updatePreferences(eq("local-web:visitor"), anyList())).thenReturn(List.of());

        LocalChatPreferenceCaptureService service = new LocalChatPreferenceCaptureService(references, provider);
        var result = service.recordSelectedExternalCandidate("local-web:visitor", "POSITIVE");

        assertThat(result.recorded()).isTrue();
        assertThat(result.candidateName()).isEqualTo("黑色牛仔裤");
        ArgumentCaptor<List<FashionPreferenceUpdate>> updates = ArgumentCaptor.forClass(List.class);
        verify(core).updatePreferences(eq("local-web:visitor"), updates.capture());
        assertThat(updates.getValue()).extracting(FashionPreferenceUpdate::dimensionCode)
                .containsExactly("CATEGORY", "COLOR", "FIT", "PATTERN", "STYLE");
        assertThat(updates.getValue()).allSatisfy(update -> {
            assertThat(update.polarity()).isEqualTo("POSITIVE");
            assertThat(update.weight()).isEqualByComparingTo("0.45");
            assertThat(update.confidence()).isEqualByComparingTo("0.60");
            assertThat(update.source()).isEqualTo("WEB_CLICK_FEEDBACK");
        });
    }

    @Test
    void doesNotGuessPreferencesWhenCandidateHasNoKnownAttributes() {
        TemporaryGarmentReferenceStore references = mock(TemporaryGarmentReferenceStore.class);
        ObjectProvider<FashionCoreService> provider = mock(ObjectProvider.class);
        FashionCoreService core = mock(FashionCoreService.class);
        when(provider.getIfAvailable()).thenReturn(core);
        when(references.selectedExternalCandidate("local-web:visitor")).thenReturn(Optional.of(
                new TemporaryGarmentReferenceStore.ExternalCandidate("candidate-2", "待核验候选",
                        "UNKNOWN", "UNKNOWN", "UNKNOWN", "UNKNOWN", "UNKNOWN", List.of(),
                        "asset-2", 1, "EXACT", "ACCEPTED")));

        var result = new LocalChatPreferenceCaptureService(references, provider)
                .recordSelectedExternalCandidate("local-web:visitor", "NEGATIVE");

        assertThat(result.recorded()).isFalse();
        verify(core, org.mockito.Mockito.never()).updatePreferences(eq("local-web:visitor"), anyList());
    }

    @Test
    void persistsLowWeightPreferencesForClickedCatalogCandidateToo() {
        String userId = "local-web:visitor";
        TemporaryGarmentReferenceStore references = mock(TemporaryGarmentReferenceStore.class);
        ObjectProvider<FashionCoreService> coreProvider = mock(ObjectProvider.class);
        FashionCoreService core = mock(FashionCoreService.class);
        when(coreProvider.getIfAvailable()).thenReturn(core);
        FashionExternalSelectionStore selections = new FashionExternalSelectionStore();
        selections.openRecommendation(userId, "rec-catalog", "", List.of(
                new FashionExternalSelectionStore.RecommendationOption(1, "candidate-catalog")));
        selections.selectOption(userId, "rec-catalog", "candidate-catalog");
        FashionDatasetCandidateService dataset = mock(FashionDatasetCandidateService.class);
        when(dataset.findByCandidateCode("candidate-catalog")).thenReturn(Optional.of(new FashionExternalCandidate(
                "candidate-catalog", "米白针织上衣", "TOP", "KNIT_TOP", "UNISEX", "BEIGE",
                List.of(), List.of("CASUAL", "MINIMAL"), List.of("SPRING"), List.of("DAILY"), "REGULAR",
                "SOLID", 1, "look-catalog", 3L, 1, 0.9, "asset-catalog", 1,
                "image/png", "", "f".repeat(64))));
        ObjectProvider<FashionExternalSelectionStore> selectionProvider = mock(ObjectProvider.class);
        ObjectProvider<FashionDatasetCandidateService> datasetProvider = mock(ObjectProvider.class);
        when(selectionProvider.getIfAvailable()).thenReturn(selections);
        when(datasetProvider.getIfAvailable()).thenReturn(dataset);
        when(core.updatePreferences(eq(userId), anyList())).thenReturn(List.of());

        var result = new LocalChatPreferenceCaptureService(
                references, coreProvider, selectionProvider, datasetProvider)
                .recordSelectedExternalCandidate(userId, "POSITIVE");

        assertThat(result.recorded()).isTrue();
        assertThat(result.candidateName()).isEqualTo("米白针织上衣");
        ArgumentCaptor<List<FashionPreferenceUpdate>> updates = ArgumentCaptor.forClass(List.class);
        verify(core).updatePreferences(eq(userId), updates.capture());
        assertThat(updates.getValue()).extracting(FashionPreferenceUpdate::dimensionCode)
                .contains("CATEGORY", "COLOR", "STYLE");
    }
}
