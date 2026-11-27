package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.persistence.FashionExternalSelectionRepository;
import com.example.ykdsummer.fashion.persistence.FashionSentArtifactBindingRepository.FashionSentArtifactBinding;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class FashionExternalSelectionStoreTest {

    @Test
    void locksAQuotedExternalCandidateAndExposesOnlyInternalExecutionContext() {
        FashionExternalSelectionStore store = new FashionExternalSelectionStore();
        FashionSentArtifactBinding binding = binding("DATASET-LOOK-1-1");

        store.selectAnchor("user-a", binding);

        assertThat(store.currentAnchor("user-a")).get()
                .extracting(FashionExternalSelectionRepository.Anchor::candidateCode)
                .isEqualTo("DATASET-LOOK-1-1");
        assertThat(store.contextFor("user-a"))
                .contains("EXTERNAL_CANDIDATE", "DATASET-LOOK-1-1", "不能把它说成个人衣柜单品");
    }

    @Test
    void persistsAndClearsTheExternalAnchorWhenDurableStoreIsAvailable() {
        FashionExternalSelectionStore store = new FashionExternalSelectionStore();
        FashionExternalSelectionRepository repository = mock(FashionExternalSelectionRepository.class);
        store.setDurable(repository);
        FashionSentArtifactBinding binding = binding("DATASET-LOOK-2-1");

        store.selectAnchor("user-a", binding);
        verify(repository).saveAnchor("user-a", store.currentAnchor("user-a").orElseThrow());

        store.clear("user-a");
        verify(repository).clear("user-a");
        assertThat(store.currentAnchor("user-a")).isEmpty();
    }

    @Test
    void keepsTheLatestCompanionOptionsAndLocksOnlyAnExistingRank() {
        FashionExternalSelectionStore store = new FashionExternalSelectionStore();
        store.openRecommendation("user-a", "rec-1", "DATASET-LOOK-1-1", java.util.List.of(
                new FashionExternalSelectionStore.RecommendationOption(1, "DATASET-LOOK-2-1"),
                new FashionExternalSelectionStore.RecommendationOption(2, "DATASET-LOOK-3-1")));

        assertThat(store.contextFor("user-a")).contains("rec-1", "1=DATASET-LOOK-2-1", "等待用户选择");
        assertThat(store.selectOption("user-a", 2)).get()
                .extracting(FashionExternalSelectionStore.Selection::candidateCode)
                .isEqualTo("DATASET-LOOK-3-1");
        assertThat(store.selectOption("user-a", 3)).isEmpty();
        assertThat(store.contextFor("user-a")).contains("已锁定第2套");
    }

    @Test
    void selectsExternalCompanionOnlyByRecommendationAndCandidateIdentity() {
        FashionExternalSelectionStore store = new FashionExternalSelectionStore();
        store.openRecommendation("user-a", "rec-1", "ANCHOR-1", java.util.List.of(
                new FashionExternalSelectionStore.RecommendationOption(1, "CANDIDATE-1"),
                new FashionExternalSelectionStore.RecommendationOption(2, "CANDIDATE-2")));

        assertThat(store.selectOption("user-a", "stale-rec", "CANDIDATE-1")).isEmpty();
        assertThat(store.selectOption("user-a", "rec-1", "not-in-this-page")).isEmpty();
        assertThat(store.selectOption("user-a", "rec-1", "CANDIDATE-2")).get()
                .extracting(FashionExternalSelectionStore.Selection::rank)
                .isEqualTo(2);
    }

    private static FashionSentArtifactBinding binding(String candidateCode) {
        Instant now = Instant.now();
        return new FashionSentArtifactBinding(
                "EXTERNAL_CANDIDATE", candidateCode, "LOOK-1", 1L, 1,
                "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
                "asset-1", 1, 1, now, now.plusSeconds(600));
    }
}
