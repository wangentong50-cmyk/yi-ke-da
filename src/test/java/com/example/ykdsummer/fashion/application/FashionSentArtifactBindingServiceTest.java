package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.persistence.FashionSentArtifactBindingRepository;
import com.example.ykdsummer.fashion.persistence.FashionSentArtifactBindingRepository.FashionSentArtifactBinding;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FashionSentArtifactBindingServiceTest {

    @Test
    void recordsAndResolvesAnExternalCandidateByExactImageSha() {
        byte[] bytes = new byte[]{1, 2, 3, 4};
        FashionDatasetCandidateService candidates = mock(FashionDatasetCandidateService.class);
        FashionSentArtifactBindingRepository repository = mock(FashionSentArtifactBindingRepository.class);
        ObjectProvider<FashionSentArtifactBindingRepository> provider = mockProvider(repository);
        FashionExternalCandidate candidate = candidate(FashionSentArtifactBindingService.sha256(bytes));
        when(candidates.findByImageSha256(FashionSentArtifactBindingService.sha256(bytes)))
                .thenReturn(List.of(candidate));

        FashionSentArtifactBindingService service = new FashionSentArtifactBindingService(candidates, provider);
        service.recordSentImage("user-a", "message-1", bytes, 2);

        verify(repository).save(any(), any());
        assertThat(service.resolve("user-a", bytes)).satisfies(resolution -> {
            assertThat(resolution.unique()).isTrue();
            assertThat(resolution.binding().candidateCode()).isEqualTo("DATASET-LOOK-1-1");
            assertThat(resolution.binding().displayRank()).isEqualTo(2);
        });
    }

    @Test
    void refusesToChooseWhenTheSameSentImageMapsToMultipleCandidates() {
        byte[] bytes = new byte[]{9, 8, 7};
        String sha256 = FashionSentArtifactBindingService.sha256(bytes);
        FashionDatasetCandidateService candidates = mock(FashionDatasetCandidateService.class);
        ObjectProvider<FashionSentArtifactBindingRepository> provider = mockProvider(null);
        when(candidates.findByImageSha256(sha256))
                .thenReturn(List.of(
                        candidate(sha256, "DATASET-A"),
                        candidate(sha256, "DATASET-B")));

        FashionSentArtifactBindingService service = new FashionSentArtifactBindingService(candidates, provider);
        service.recordSentImage("user-a", "message-1", bytes, 1);

        assertThat(service.resolve("user-a", bytes).status())
                .isEqualTo(FashionSentArtifactBindingService.Status.AMBIGUOUS);
        assertThat(service.resolve("user-a", bytes).binding()).isNull();
    }

    @Test
    void keepsHighDisplayRanksForLargeRecommendationBatches() {
        byte[] bytes = new byte[]{5, 6, 7, 8};
        String sha256 = FashionSentArtifactBindingService.sha256(bytes);
        FashionDatasetCandidateService candidates = mock(FashionDatasetCandidateService.class);
        FashionSentArtifactBindingRepository repository = mock(FashionSentArtifactBindingRepository.class);
        when(candidates.findByImageSha256(sha256)).thenReturn(List.of(candidate(sha256)));

        FashionSentArtifactBindingService service = new FashionSentArtifactBindingService(
                candidates, mockProvider(repository));
        service.recordSentImage("user-a", "message-1", bytes, 16);

        assertThat(service.resolve("user-a", bytes).binding().displayRank()).isEqualTo(16);
        verify(repository).save(any(), org.mockito.ArgumentMatchers.argThat(binding -> binding.displayRank() == 16));
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<FashionSentArtifactBindingRepository> mockProvider(
            FashionSentArtifactBindingRepository repository) {
        ObjectProvider<FashionSentArtifactBindingRepository> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(repository);
        return provider;
    }

    private static FashionExternalCandidate candidate(String sha256) {
        return candidate(sha256, "DATASET-LOOK-1-1");
    }

    private static FashionExternalCandidate candidate(String sha256, String code) {
        return new FashionExternalCandidate(
                code, "牛仔马甲", "OUTERWEAR", "VEST", "UNISEX", "BLUE", List.of(),
                List.of("CASUAL"), List.of("SUMMER"), List.of("TRAVEL"), "REGULAR", "SOLID", 1,
                "LOOK-1", 1L, 1, 0.9d, "asset-1", 1, "image/png", "", sha256);
    }
}
