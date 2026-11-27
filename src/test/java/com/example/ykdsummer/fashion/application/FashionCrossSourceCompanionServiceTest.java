package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionExternalScenarioContext;
import com.example.ykdsummer.fashion.domain.FashionImageAsset;
import com.example.ykdsummer.fashion.domain.SemanticWardrobeMatch;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.persistence.FashionSentArtifactBindingRepository.FashionSentArtifactBinding;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FashionCrossSourceCompanionServiceTest {

    @Test
    void personalTopUsesExternalVectorLaneForARealBottom() {
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        FashionSemanticSearchService wardrobeSemantic = mock(FashionSemanticSearchService.class);
        FashionDatasetCandidateService external = mock(FashionDatasetCandidateService.class);
        FashionExternalSelectionStore externalSelections = new FashionExternalSelectionStore();
        WardrobeItem top = item(61, "灰色短袖", "TOP", "T_SHIRT", "GRAY");
        FashionExternalCandidate bottom = candidate(
                "DATASET-001-2", "黑色直筒裤", "BOTTOM", "STRAIGHT_PANTS", "BLACK", 0.88d);
        when(wardrobe.ownedWardrobeItem("user-1", 61)).thenReturn(Optional.of(top));
        when(wardrobe.primaryWardrobeImage("user-1", 61))
                .thenReturn(Optional.of(new FashionImageAsset(101, "personal-top", 1, "image/png")));
        when(external.searchWithSemanticQuery(any(), anyString())).thenReturn(
                new FashionDatasetSearchResult(
                        List.of(bottom), "query", "BOTTOM", 8, 5, 0, 5,
                        0, 0, false, List.of(), true, 0, Set.of()));
        when(external.image(bottom)).thenReturn(Optional.of(new byte[]{1, 2, 3}));
        FashionCrossSourceCompanionService service = new FashionCrossSourceCompanionService(
                wardrobe, wardrobeSemantic, external, externalSelections);

        FashionCrossSourceCompanionService.Result result = service.recommend(
                "user-1", "PERSONAL_WARDROBE", "EXTERNAL_CANDIDATE", 61L, null,
                scenario(), 3);

        assertThat(result.mode()).isEqualTo("PERSONAL_WARDROBE_TO_EXTERNAL_CANDIDATE");
        assertThat(result.semanticAvailable()).isTrue();
        assertThat(result.vectorHits()).isEqualTo(8);
        assertThat(result.options()).singleElement().satisfies(option -> {
            assertThat(option.retrievalChannel()).isEqualTo("SEMANTIC_VECTOR");
            assertThat(option.garments())
                    .extracting(FashionSelectedOutfitStore.Garment::scope)
                    .containsExactly("PERSONAL_WARDROBE", "EXTERNAL_CANDIDATE");
            assertThat(option.garments().get(1).role()).isEqualTo("BOTTOM");
        });
        assertThat(result.semanticQuery()).contains("灰色短袖", "杭州", "31°C", "寻找下装");
    }

    @Test
    void quotedExternalTopUsesUserIsolatedWardrobeVectorsForARealBottom() {
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        FashionSemanticSearchService wardrobeSemantic = mock(FashionSemanticSearchService.class);
        FashionDatasetCandidateService external = mock(FashionDatasetCandidateService.class);
        FashionExternalSelectionStore externalSelections = new FashionExternalSelectionStore();
        FashionExternalCandidate top = candidate(
                "DATASET-002-1", "蓝色牛仔夹克", "OUTERWEAR", "DENIM_JACKET", "BLUE", 0.91d);
        WardrobeItem bottom = item(66, "黑色宽松牛仔裤", "BOTTOM", "JEANS", "BLACK");
        externalSelections.selectAnchor("user-2", new FashionSentArtifactBinding(
                "EXTERNAL_CANDIDATE", top.candidateCode(), "002", 2, 1, "a".repeat(64),
                top.imageAssetId(), top.imageAssetVersion(), 1, Instant.now(), Instant.now().plusSeconds(1800)));
        when(external.findByCandidateCode(top.candidateCode())).thenReturn(Optional.of(top));
        when(wardrobeSemantic.search(anyString(), anyString(), any(), anyInt()))
                .thenReturn(List.of(new SemanticWardrobeMatch(bottom, 0.84d)));
        when(wardrobe.primaryWardrobeImage("user-2", 66))
                .thenReturn(Optional.of(new FashionImageAsset(202, "personal-bottom", 2, "image/png")));
        FashionCrossSourceCompanionService service = new FashionCrossSourceCompanionService(
                wardrobe, wardrobeSemantic, external, externalSelections);

        FashionCrossSourceCompanionService.Result result = service.recommend(
                "user-2", "EXTERNAL_CANDIDATE", "PERSONAL_WARDROBE", null, null,
                scenario(), 3);

        assertThat(result.mode()).isEqualTo("EXTERNAL_CANDIDATE_TO_PERSONAL_WARDROBE");
        assertThat(result.vectorHits()).isEqualTo(1);
        assertThat(result.options()).singleElement().satisfies(option -> {
            assertThat(option.retrievalChannel()).isEqualTo("SEMANTIC_VECTOR");
            assertThat(option.garments())
                    .extracting(FashionSelectedOutfitStore.Garment::scope)
                    .containsExactly("EXTERNAL_CANDIDATE", "PERSONAL_WARDROBE");
            assertThat(option.garments().get(1).wardrobeItemId()).isEqualTo(66);
            assertThat(option.garments().get(1).role()).isEqualTo("BOTTOM");
        });
    }

    @Test
    void externalTopReturnsThreeDistinctPersonalBottomOptions() {
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        FashionSemanticSearchService wardrobeSemantic = mock(FashionSemanticSearchService.class);
        FashionDatasetCandidateService external = mock(FashionDatasetCandidateService.class);
        FashionExternalSelectionStore externalSelections = new FashionExternalSelectionStore();
        FashionExternalCandidate top = candidate(
                "DATASET-004-1", "蓝色牛仔夹克", "OUTERWEAR", "DENIM_JACKET", "BLUE", 0.91d);
        List<WardrobeItem> bottoms = List.of(
                item(66, "黑色宽松裤", "BOTTOM", "JEANS", "BLACK"),
                item(67, "黑色宽松裤", "BOTTOM", "JEANS", "BLACK"),
                item(68, "黑色宽松裤", "BOTTOM", "JEANS", "BLACK"));
        externalSelections.selectAnchor("user-3", new FashionSentArtifactBinding(
                "EXTERNAL_CANDIDATE", top.candidateCode(), "004", 4, 1, "a".repeat(64),
                top.imageAssetId(), top.imageAssetVersion(), 1, Instant.now(), Instant.now().plusSeconds(1800)));
        when(external.findByCandidateCode(top.candidateCode())).thenReturn(Optional.of(top));
        when(wardrobeSemantic.search(anyString(), anyString(), any(), anyInt()))
                .thenReturn(List.of(
                        new SemanticWardrobeMatch(bottoms.get(0), 0.91d),
                        new SemanticWardrobeMatch(bottoms.get(1), 0.88d),
                        new SemanticWardrobeMatch(bottoms.get(2), 0.84d)));
        when(wardrobe.primaryWardrobeImage("user-3", 66))
                .thenReturn(Optional.of(new FashionImageAsset(206, "personal-bottom-1", 1, "image/png")));
        when(wardrobe.primaryWardrobeImage("user-3", 67))
                .thenReturn(Optional.of(new FashionImageAsset(207, "personal-bottom-2", 1, "image/png")));
        when(wardrobe.primaryWardrobeImage("user-3", 68))
                .thenReturn(Optional.of(new FashionImageAsset(208, "personal-bottom-3", 1, "image/png")));
        FashionCrossSourceCompanionService service = new FashionCrossSourceCompanionService(
                wardrobe, wardrobeSemantic, external, externalSelections);

        FashionCrossSourceCompanionService.Result result = service.recommend(
                "user-3", "EXTERNAL_CANDIDATE", "PERSONAL_WARDROBE", null, "下装",
                scenario(), 3);

        assertThat(result.options()).hasSize(3);
        assertThat(result.options()).extracting(option -> option.garments().get(1).wardrobeItemId())
                .containsExactly(66L, 67L, 68L);
        assertThat(result.options()).extracting(option -> option.garments().get(1).displayName())
                .allMatch(value -> value.contains("候选"));
    }

    @Test
    void replacementSkipsThePreviouslyShownExternalCompanion() {
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        FashionSemanticSearchService wardrobeSemantic = mock(FashionSemanticSearchService.class);
        FashionDatasetCandidateService external = mock(FashionDatasetCandidateService.class);
        WardrobeItem top = item(61, "灰色短袖", "TOP", "T_SHIRT", "GRAY");
        FashionExternalCandidate oldBottom = candidate(
                "DATASET-001-2", "黑色直筒裤", "BOTTOM", "STRAIGHT_PANTS", "BLACK", 0.91d);
        FashionExternalCandidate newBottom = candidate(
                "DATASET-003-2", "蓝色宽松裤", "BOTTOM", "PANTS", "BLUE", 0.87d);
        when(wardrobe.ownedWardrobeItem("user-1", 61)).thenReturn(Optional.of(top));
        when(wardrobe.primaryWardrobeImage("user-1", 61))
                .thenReturn(Optional.of(new FashionImageAsset(101, "personal-top", 1, "image/png")));
        when(external.searchWithSemanticQuery(any(), anyString())).thenReturn(new FashionDatasetSearchResult(
                List.of(oldBottom, newBottom), "query", "BOTTOM", 8, 5, 0, 5,
                0, 0, false, List.of(), true, 0, Set.of()));
        when(external.image(oldBottom)).thenReturn(Optional.of(new byte[]{1}));
        when(external.image(newBottom)).thenReturn(Optional.of(new byte[]{2}));
        FashionCrossSourceCompanionService service = new FashionCrossSourceCompanionService(
                wardrobe, wardrobeSemantic, external, new FashionExternalSelectionStore());
        String oldKey = "EXTERNAL_CANDIDATE:BOTTOM:DATASET-001-2|PERSONAL_WARDROBE:TOP:61";

        FashionCrossSourceCompanionService.Result result = service.recommend(
                "user-1", "PERSONAL_WARDROBE", "EXTERNAL_CANDIDATE", 61L, null,
                scenario(), 1, Set.of(oldKey));

        assertThat(result.options()).singleElement().satisfies(option ->
                assertThat(option.garments().get(1).candidateCode()).isEqualTo("DATASET-003-2"));
    }

    @Test
    void keepsDistinctCandidateCodesWithSameDisplayNameAndMakesThemReadable() {
        FashionCoreService wardrobe = mock(FashionCoreService.class);
        FashionSemanticSearchService wardrobeSemantic = mock(FashionSemanticSearchService.class);
        FashionDatasetCandidateService external = mock(FashionDatasetCandidateService.class);
        WardrobeItem top = item(61, "灰色短袖", "TOP", "T_SHIRT", "GRAY");
        FashionExternalCandidate first = candidate(
                "DATASET-101-2", "黑色宽松T恤", "TOP", "T_SHIRT", "BLACK", 0.91d);
        FashionExternalCandidate second = candidate(
                "DATASET-102-2", "黑色宽松T恤", "TOP", "T_SHIRT", "BLACK", 0.89d);
        when(wardrobe.ownedWardrobeItem("user-1", 61)).thenReturn(Optional.of(top));
        when(wardrobe.primaryWardrobeImage("user-1", 61))
                .thenReturn(Optional.of(new FashionImageAsset(101, "personal-top", 1, "image/png")));
        when(external.searchWithSemanticQuery(any(), anyString())).thenReturn(
                new FashionDatasetSearchResult(
                        List.of(first, second), "query", "TOP", 8, 2, 0, 2,
                        0, 0, false, List.of(), true, 0, Set.of()));
        when(external.image(first)).thenReturn(Optional.of(new byte[]{1}));
        when(external.image(second)).thenReturn(Optional.of(new byte[]{2}));
        FashionCrossSourceCompanionService service = new FashionCrossSourceCompanionService(
                wardrobe, wardrobeSemantic, external, new FashionExternalSelectionStore());

        FashionCrossSourceCompanionService.Result result = service.recommend(
                "user-1", "PERSONAL_WARDROBE", "EXTERNAL_CANDIDATE", 61L, null,
                scenario(), 3);

        assertThat(result.options()).hasSize(2);
        assertThat(result.options()).extracting(option -> option.garments().get(1).candidateCode())
                .containsExactly("DATASET-101-2", "DATASET-102-2");
        assertThat(result.options()).extracting(option -> option.garments().get(1).displayName())
                .allMatch(value -> value.contains("候选"));
    }

    private static FashionExternalScenarioContext scenario() {
        return new FashionExternalScenarioContext(
                "杭州", "明天", "杭州 31°C 多云", List.of("出游"),
                List.of("夏季"), List.of("休闲"), null);
    }

    private static WardrobeItem item(long id, String name, String parent, String category, String color) {
        Instant now = Instant.now();
        return new WardrobeItem(
                id, 1122, "instance", name, parent, category, color, List.of(),
                List.of("CASUAL"), "RELAXED", "SOLID", List.of("SUMMER"), List.of("TRAVEL"),
                "COTTON", "ACTIVE", "READY", 1, BigDecimal.ONE, "USER",
                "", "1.0.0", "{}", now, now);
    }

    private static FashionExternalCandidate candidate(
            String code, String name, String category, String subCategory, String color, double score
    ) {
        return new FashionExternalCandidate(
                code, name, category, subCategory, "UNISEX", color, List.of(),
                List.of("CASUAL"), List.of("SUMMER"), List.of("TRAVEL"), "RELAXED",
                "SOLID", 1, "look-" + code, 2, code.endsWith("-1") ? 1 : 2,
                score, "asset-" + code, 1, "image/png", "", "b".repeat(64));
    }
}
