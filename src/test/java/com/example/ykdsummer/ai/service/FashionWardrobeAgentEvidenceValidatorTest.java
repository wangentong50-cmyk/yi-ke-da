package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.AgentTaskContract;
import com.example.ykdsummer.fashion.application.FashionCoreService;
import com.example.ykdsummer.fashion.domain.ClothingCandidate;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionImageAsset;
import com.example.ykdsummer.fashion.application.FashionDatasetCandidateService;
import com.example.ykdsummer.fashion.domain.GarmentDraftVersion;
import com.example.ykdsummer.fashion.persistence.FashionWardrobeIngestionRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FashionWardrobeAgentEvidenceValidatorTest {

    @Test
    void acceptsOnlyOwnedCandidatesWithExistingRequestedDraftVersions() {
        FashionWardrobeIngestionRepository wardrobe = mock(FashionWardrobeIngestionRepository.class);
        when(wardrobe.candidate("user-1", "candidate-1"))
                .thenReturn(Optional.of(mock(ClothingCandidate.class)));
        GarmentDraftVersion version = mock(GarmentDraftVersion.class);
        when(version.versionNumber()).thenReturn(2);
        when(wardrobe.draftVersions("user-1", "candidate-1")).thenReturn(List.of(version));

        var validation = new FashionWardrobeAgentEvidenceValidator(wardrobe).validate(
                "user-1", AgentTaskContract.Role.RETRIEVER,
                List.of("candidate-1@v2", "candidate-1@v9", "not-owned@v1"), List.of("evidence-1"));

        assertThat(validation.authoritative()).isTrue();
        assertThat(validation.candidateRefs()).containsExactly("candidate-1@v2");
        assertThat(validation.evidenceIds()).containsExactly("evidence-1");
        assertThat(validation.warnings())
                .contains("candidate_version_not_found", "candidate_not_owned_or_missing");
    }

    @Test
    void candidateWithoutVersionOnlyNeedsAnOwnedCandidate() {
        FashionWardrobeIngestionRepository wardrobe = mock(FashionWardrobeIngestionRepository.class);
        when(wardrobe.candidate("user-1", "candidate-1"))
                .thenReturn(Optional.of(mock(ClothingCandidate.class)));

        var validation = new FashionWardrobeAgentEvidenceValidator(wardrobe).validate(
                "user-1", AgentTaskContract.Role.RETRIEVER,
                List.of("candidate-1"), List.of());

        assertThat(validation.candidateRefs()).containsExactly("candidate-1");
        assertThat(validation.warnings()).isEmpty();
    }

    @Test
    void acceptsOwnedWardrobeItemReferencesWithPrimaryImageVersions() {
        FashionWardrobeIngestionRepository wardrobe = mock(FashionWardrobeIngestionRepository.class);
        FashionCoreService wardrobeItems = mock(FashionCoreService.class);
        when(wardrobeItems.ownedWardrobeItem("user-1", 79L))
                .thenReturn(Optional.of(mock(com.example.ykdsummer.fashion.domain.WardrobeItem.class)));
        when(wardrobeItems.primaryWardrobeImage("user-1", 79L))
                .thenReturn(Optional.of(new FashionImageAsset(701L, "img_wardrobe", 1, "image/jpeg")));

        var validation = new FashionWardrobeAgentEvidenceValidator(wardrobe, null, wardrobeItems).validate(
                "user-1", AgentTaskContract.Role.RETRIEVER,
                List.of("79@v1", "79@v2", "missing@v1"), List.of("search_wardrobe"));

        assertThat(validation.authoritative()).isTrue();
        assertThat(validation.candidateRefs()).containsExactly("79@v1");
        assertThat(validation.evidenceIds()).containsExactly("search_wardrobe");
        assertThat(validation.warnings()).contains("candidate_version_not_found", "candidate_not_owned_or_missing");
    }

    @Test
    void validatesPublicCandidateInItsOwnIdentitySpace() {
        FashionWardrobeIngestionRepository wardrobe = mock(FashionWardrobeIngestionRepository.class);
        FashionDatasetCandidateService references = mock(FashionDatasetCandidateService.class);
        FashionExternalCandidate candidate = mock(FashionExternalCandidate.class);
        when(references.findByCandidateCode("public-1")).thenReturn(Optional.of(candidate));
        when(candidate.imageAssetVersion()).thenReturn(3);

        var validation = new FashionWardrobeAgentEvidenceValidator(wardrobe, references).validate(
                "user-1", AgentTaskContract.Role.RETRIEVER,
                List.of("public-1@v3", "public-1@v9"), List.of("evidence-1"), "PUBLIC_REFERENCE");

        assertThat(validation.candidateRefs()).containsExactly("public-1@v3");
        assertThat(validation.warnings()).containsExactly("external_candidate_version_not_found");
    }
}
