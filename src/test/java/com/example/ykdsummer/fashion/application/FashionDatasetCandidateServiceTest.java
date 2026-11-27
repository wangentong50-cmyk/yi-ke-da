package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionSearchRelaxations;
import com.example.ykdsummer.fashion.domain.FashionUserPreference;
import com.example.ykdsummer.fashion.domain.SemanticReferenceGarmentMatch;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import java.util.List;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class FashionDatasetCandidateServiceTest {
    @Test void twoVectorQueriesUnionBeforeTheSameCategoryGateAndRanking() {
        var references=mock(FashionReferenceService.class);
        var semantic=mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider=mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        var original=look(310,"original",garment(310,1,"原查询上衣"));
        var expanded=look(311,"expanded",garment(311,1,"知识补充上衣"));
        var wrong=look(312,"wrong",bottomGarment(312,1,"错误下装","TROUSERS"));
        var first=new SemanticReferenceGarmentMatch(original,original.garments().getFirst(),.91);
        var second=new SemanticReferenceGarmentMatch(expanded,expanded.garments().getFirst(),.95);
        var sibling=new SemanticReferenceGarmentMatch(wrong,wrong.garments().getFirst(),.99);
        when(semantic.searchQualifiedGarments(org.mockito.ArgumentMatchers.eq("原查询"),any(),anyInt()))
            .thenReturn(new FashionReferenceSemanticSearchService.GarmentSearchResult(List.of(first),List.of(first),1,true));
        when(semantic.searchQualifiedGarments(org.mockito.ArgumentMatchers.eq("知识补充查询"),any(),anyInt()))
            .thenReturn(new FashionReferenceSemanticSearchService.GarmentSearchResult(List.of(first,second,sibling),List.of(first,second,sibling),3,true));
        var result=new FashionDatasetCandidateService(references,provider).searchForStyling(
            new FashionProductSearch(null,"TOP",null,null,null,null,null,null,2),"原查询","知识补充查询",List.of(),java.util.Set.of());
        assertThat(result.candidates()).extracting(FashionExternalCandidate::candidateCode)
            .containsExactly("DATASET-original-1","DATASET-expanded-1");
        assertThat(result.semanticHits()).isEqualTo(3);
        assertThat(result.categoryRejected()).isGreaterThanOrEqualTo(1);
        org.mockito.Mockito.verify(semantic).searchQualifiedGarments(org.mockito.ArgumentMatchers.eq("原查询"),any(),anyInt());
        org.mockito.Mockito.verify(semantic).searchQualifiedGarments(org.mockito.ArgumentMatchers.eq("知识补充查询"),any(),anyInt());
    }

    @Test void failedKnowledgeLaneKeepsOriginalProductCandidates() {
        var references=mock(FashionReferenceService.class);
        var semantic=mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider=mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        var original=look(313,"kept",garment(313,1,"原查询上衣"));
        var match=new SemanticReferenceGarmentMatch(original,original.garments().getFirst(),.9);
        when(semantic.searchQualifiedGarments(org.mockito.ArgumentMatchers.eq("原查询"),any(),anyInt()))
            .thenReturn(new FashionReferenceSemanticSearchService.GarmentSearchResult(List.of(match),List.of(match),1,true));
        when(semantic.searchQualifiedGarments(org.mockito.ArgumentMatchers.eq("知识补充查询"),any(),anyInt()))
            .thenThrow(new IllegalStateException("knowledge lane unavailable"));
        var result=new FashionDatasetCandidateService(references,provider).searchForStyling(
            new FashionProductSearch(null,"TOP",null,null,null,null,null,null,1),"原查询","知识补充查询",List.of(),java.util.Set.of());
        assertThat(result.candidates()).extracting(FashionExternalCandidate::candidateCode).containsExactly("DATASET-kept-1");
    }
    @Test void sameLookPolicyLookupExcludesGarmentsRejectedByCurrentWeatherOrVisualGate() {
        var references=mock(FashionReferenceService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider=mock(ObjectProvider.class);
        var summer=bottomGarment(77,1,"夏装","SHORTS");when(summer.seasonTags()).thenReturn(List.of("SUMMER"));
        var autumn=bottomGarment(77,2,"秋装","JEANS");when(autumn.seasonTags()).thenReturn(List.of("AUTUMN"));
        var l=look(77,"policy-look",summer);
        when(l.garments()).thenReturn(List.of(summer,autumn));when(references.activeById(77)).thenReturn(java.util.Optional.of(l));
        var service=new FashionDatasetCandidateService(references,provider);
        try(var scope=VisualRecommendationContext.open(new VisualRecommendationContext.State(java.util.Set.of(),g->g.seasonTags().contains("AUTUMN")))) {
            assertThat(service.findPolicyAllowedBySourceLookId(77)).extracting(FashionExternalCandidate::displayName).containsExactly("秋装");
        }
        assertThat(service.findBySourceLookId(77)).hasSize(2);
    }

    @Test
    void aCompleteExplicitPreferenceIsRecoveredBeforeHigherVectorAlternatives() {
        var references = mock(FashionReferenceService.class);
        var semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        var loose1=look(900L,"loose1",garment(900L,1,"宽松上衣一"));
        var loose2=look(901L,"loose2",garment(901L,1,"宽松上衣二"));
        var regular=look(902L,"regular",garment(902L,1,"合身上衣"));
        when(regular.garments().getFirst().fitCode()).thenReturn("REGULAR");
        var vectorPage=List.of(
                new SemanticReferenceGarmentMatch(loose1,loose1.garments().getFirst(),.99),
                new SemanticReferenceGarmentMatch(loose2,loose2.garments().getFirst(),.98));
        when(semantic.searchGarments(anyString(),any(),anyInt())).thenReturn(vectorPage);
        when(references.searchHard(any(),anyInt())).thenReturn(List.of(regular));
        var result=new FashionDatasetCandidateService(references,provider).searchWithSemanticQuery(
                new FashionProductSearch(null,"TOP",null,null,null,null,"REGULAR",null,null,2),"给我合身上衣");
        assertThat(result.usedStructuredPool()).isTrue();
        assertThat(result.candidates()).hasSize(2);
        assertThat(result.candidates().getFirst().candidateCode()).isEqualTo("DATASET-regular-1");
        assertThat(result.candidates().get(1).fitCode()).isEqualTo("RELAXED");
    }

    @Test
    void stopsBeforeSemanticOrStructuredRetrievalWhenHardPredicatesConflict() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        FashionDatasetSearchResult result = service.searchWithDiagnostics(new FashionProductSearch(
                "要长袖，不要长袖上衣", "TOP", null, null, null, null, null, null, 3));

        assertThat(result.requiresClarification()).isTrue();
        assertThat(result.candidates()).isEmpty();
        assertThat(result.semanticHits()).isZero();
        assertThat(result.structuredPoolHits()).isZero();
        assertThat(result.conflicts()).singleElement()
                .satisfies(conflict -> assertThat(conflict.attribute().name()).isEqualTo("SLEEVE"));
        verifyNoInteractions(semantic, references);
    }

    @Test
    void supplementsAnAvailableSemanticPageWhenHardMatchesDoNotFillTheRequestedCount() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);

        FashionReferenceLook firstLook = look(8L, "look-8", garment(8L, 1, "灰色短袖"));
        FashionReferenceLook secondLook = look(9L, "look-9", garment(9L, 1, "黑色短袖"));
        FashionReferenceLook thirdLook = look(10L, "look-10", garment(10L, 1, "白色短袖"));
        FashionReferenceLook fourthLook = look(11L, "look-11", garment(11L, 1, "蓝色短袖"));
        FashionReferenceLook fifthLook = look(12L, "look-12", garment(12L, 1, "绿色短袖"));
        FashionReferenceGarment firstGarment = firstLook.garments().getFirst();
        FashionReferenceGarment secondGarment = secondLook.garments().getFirst();
        FashionReferenceGarment thirdGarment = thirdLook.garments().getFirst();
        when(semantic.searchGarments(anyString(), any(), anyInt()))
                .thenReturn(List.of(
                        new SemanticReferenceGarmentMatch(firstLook, firstGarment, 0.92d),
                        new SemanticReferenceGarmentMatch(secondLook, secondGarment, 0.91d),
                        new SemanticReferenceGarmentMatch(thirdLook, thirdGarment, 0.90d)));
        when(references.searchHard(any(), anyInt())).thenReturn(List.of(fourthLook, fifthLook));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        var result = service.searchWithDiagnostics(new FashionProductSearch(
                "短袖", "TOP", null, null, null, null, null, null, 5));

        assertThat(result.candidates()).extracting(value -> value.candidateCode())
                .containsExactly(
                        "DATASET-look-8-1", "DATASET-look-9-1", "DATASET-look-10-1",
                        "DATASET-look-11-1", "DATASET-look-12-1");
        assertThat(result.structuredPoolHits()).isEqualTo(2);
        assertThat(result.usedStructuredPool()).isTrue();
        assertThat(result.retrievalEvidence()).filteredOn(value ->
                        value.retrievalChannel().equals("STRUCTURED_ATTRIBUTE"))
                .extracting(FashionCandidateRetrievalEvidence::candidateCode)
                .containsExactly("DATASET-look-11-1", "DATASET-look-12-1");
    }

    @Test
    void recoversAFilteredSemanticPageFromTheSameParentFamilyWithHardGates() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);

        FashionReferenceLook wrongLook = look(20L, "look-20", bottomGarment(20L, 1, "牛仔短裤", "DENIM_SHORTS"));
        FashionReferenceLook rightLook = look(21L, "look-21", bottomGarment(21L, 1, "牛仔裤", "JEANS"));
        FashionReferenceGarment wrongGarment = wrongLook.garments().getFirst();
        FashionReferenceGarment rightGarment = rightLook.garments().getFirst();
        when(rightGarment.colorPrimary()).thenReturn("BLUE");
        when(rightGarment.materialTags()).thenReturn(List.of("DENIM"));
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(wrongLook, wrongGarment, 0.99d)));
        when(references.searchHard(any(), anyInt())).thenReturn(List.of(rightLook));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        var result = service.search(new FashionProductSearch("蓝色牛仔裤", "BOTTOM", null, null, null, null, null, null, 2));

        assertThat(result).extracting(FashionExternalCandidate::candidateCode)
                .containsExactly("DATASET-look-21-1");
    }

    @Test
    void recoversStructuredTargetFamilyWhenVectorPageContainsOnlySiblingCategories() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);

        FashionReferenceLook siblingLook = look(24L, "look-24", bottomGarment(24L, 1, "黑色休闲裤", "CASUAL_PANTS"));
        FashionReferenceLook targetLook = look(25L, "look-25", garment(25L, 1, "白色短袖"));
        FashionReferenceGarment siblingGarment = siblingLook.garments().getFirst();
        FashionReferenceGarment targetGarment = targetLook.garments().getFirst();
        when(targetGarment.colorPrimary()).thenReturn("WHITE");
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(siblingLook, siblingGarment, 0.98d)));
        when(references.searchHard(any(), anyInt())).thenReturn(List.of(targetLook));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        FashionDatasetSearchResult result = service.searchWithDiagnostics(new FashionProductSearch(
                "白色上衣", "TOP", null, null, null, null, null, null, 1));

        assertThat(result.candidates()).singleElement()
                .satisfies(candidate -> {
                    assertThat(candidate.candidateCode()).isEqualTo("DATASET-look-25-1");
                    assertThat(candidate.categoryCode()).isEqualTo("TOP");
                    assertThat(candidate.retrievalChannel()).isEqualTo("STRUCTURED_FALLBACK");
                });
        assertThat(result.usedStructuredPool()).isTrue();
    }

    @Test
    void usesStructuredRowsOnlyWhenSemanticPageIsEmpty() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);

        FashionReferenceLook firstLook = look(18L, "look-18", garment(18L, 1, "灰色短袖"));
        FashionReferenceLook secondLook = look(19L, "look-19", garment(19L, 1, "黑色短袖"));
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of());
        when(references.searchHard(any(), anyInt())).thenReturn(List.of(firstLook, secondLook));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        var result = service.search(new FashionProductSearch("短袖", "TOP", null, null, null, null, null, null, 2));

        assertThat(result).extracting(value -> value.candidateCode())
                .containsExactly("DATASET-look-18-1", "DATASET-look-19-1");
    }

    @Test
    void recoversStructuredMatchesWhenACompatibleSemanticPageHasNoHardHit() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);

        FashionReferenceLook semanticLook = look(22L, "look-22", garment(22L, 1, "灰色短袖"));
        FashionReferenceLook structuredLook = look(23L, "look-23", garment(23L, 1, "蓝色短袖"));
        FashionReferenceGarment semanticGarment = semanticLook.garments().getFirst();
        FashionReferenceGarment structuredGarment = structuredLook.garments().getFirst();
        when(structuredGarment.colorPrimary()).thenReturn("BLUE");
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(semanticLook, semanticGarment, 0.95d)));
        when(references.searchHard(any(), anyInt())).thenReturn(List.of(structuredLook));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        FashionDatasetSearchResult result = service.searchWithDiagnostics(new FashionProductSearch(
                "蓝色短袖上衣", "TOP", "BLUE", null, null, null, null, null, 2));

        assertThat(result.candidates()).singleElement()
                .satisfies(candidate -> {
                    assertThat(candidate.candidateCode()).isEqualTo("DATASET-look-23-1");
                    assertThat(candidate.retrievalChannel()).isEqualTo("STRUCTURED_FALLBACK");
                });
        assertThat(result.usedStructuredPool()).isTrue();
    }

    @Test
    void recoversExactSubtypeWhenVectorPageHasOnlySiblingRowsInTheSameParentFamily() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);

        FashionReferenceLook semanticLook = look(24L, "look-24", bottomGarment(24L, 1, "灰色牛仔裤", "JEANS"));
        FashionReferenceLook structuredLook = look(25L, "look-25", bottomGarment(25L, 1, "黑色运动裤", "SWEATPANTS"));
        FashionReferenceGarment structuredGarment = structuredLook.garments().getFirst();
        FashionReferenceGarment semanticGarment = semanticLook.garments().getFirst();
        when(structuredGarment.colorPrimary()).thenReturn("BLACK");
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(semanticLook, semanticGarment, 0.95d)));
        when(references.searchHard(any(), anyInt())).thenReturn(List.of(structuredLook));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        FashionDatasetSearchResult result = service.searchWithDiagnostics(new FashionProductSearch(
                "黑色卫裤", "BOTTOM", null, null, null, null, null, null, 2));

        assertThat(result.candidates()).singleElement()
                .satisfies(candidate -> {
                    assertThat(candidate.candidateCode()).isEqualTo("DATASET-look-25-1");
                    assertThat(candidate.retrievalChannel()).isEqualTo("STRUCTURED_FALLBACK");
                });
        assertThat(result.usedStructuredPool()).isTrue();
    }

    @Test
    void diversifiesBroadPantsResultsAfterSemanticRetrieval() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);

        FashionReferenceLook casualOne = look(10L, "look-10", bottomGarment(10L, 1, "休闲裤一", "CASUAL_PANTS"));
        FashionReferenceLook casualTwo = look(11L, "look-11", bottomGarment(11L, 1, "休闲裤二", "CASUAL_PANTS"));
        FashionReferenceLook jeans = look(12L, "look-12", bottomGarment(12L, 1, "牛仔裤", "JEANS"));
        FashionReferenceLook trousers = look(13L, "look-13", bottomGarment(13L, 1, "西裤", "TROUSERS"));
        FashionReferenceGarment casualOneGarment = casualOne.garments().getFirst();
        FashionReferenceGarment casualTwoGarment = casualTwo.garments().getFirst();
        FashionReferenceGarment jeansGarment = jeans.garments().getFirst();
        FashionReferenceGarment trousersGarment = trousers.garments().getFirst();
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(casualOne, casualOneGarment, 0.99d),
                new SemanticReferenceGarmentMatch(casualTwo, casualTwoGarment, 0.98d),
                new SemanticReferenceGarmentMatch(jeans, jeansGarment, 0.90d),
                new SemanticReferenceGarmentMatch(trousers, trousersGarment, 0.89d)));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        var result = service.search(new FashionProductSearch("裤子", "PANTS", null, null, null, null, null, null, 3));

        assertThat(result).extracting(FashionExternalCandidate::subCategoryCode)
                .containsExactly("CASUAL_PANTS", "JEANS", "TROUSERS");
    }

    @Test
    void persistedColorPreferenceReordersCandidatesWithoutChangingHardTargetCategory() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);

        FashionReferenceLook whiteLook = look(90L, "white-top", garment(90L, 1, "白色上衣"));
        FashionReferenceGarment white = whiteLook.garments().getFirst();
        when(white.subCategoryCode()).thenReturn("SHIRT");
        when(white.colorPrimary()).thenReturn("WHITE");
        FashionReferenceLook blackLook = look(91L, "black-top", garment(91L, 1, "黑色上衣"));
        FashionReferenceGarment black = blackLook.garments().getFirst();
        when(black.subCategoryCode()).thenReturn("T_SHIRT");
        when(black.colorPrimary()).thenReturn("BLACK");
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(whiteLook, white, 0.91d),
                new SemanticReferenceGarmentMatch(blackLook, black, 0.89d)));
        FashionUserPreference preference = new FashionUserPreference(1L, "COLOR", "BLACK", "POSITIVE",
                java.math.BigDecimal.ONE, java.math.BigDecimal.ONE, "WEB_CLICK_FEEDBACK", "clicked black item",
                java.time.Instant.now(), java.time.Instant.now());

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        var result = service.searchWithSemanticQuery(new FashionProductSearch(
                "上衣", "TOP", null, null, null, null, null, null, 2), "适合当前单品的上衣", List.of(preference));

        assertThat(result.candidates()).extracting(FashionExternalCandidate::colorPrimary)
                .containsExactly("BLACK", "WHITE");
        assertThat(result.candidates()).allSatisfy(candidate ->
                assertThat(candidate.categoryCode()).isEqualTo("TOP"));
        assertThat(result.retrievalEvidence()).filteredOn(value ->
                        value.candidateCode().equals("DATASET-black-top-1"))
                .singleElement().satisfies(value -> {
                    assertThat(value.scoreBreakdown().preferenceContribution()).isPositive();
                    assertThat(value.scoreBreakdown().signals()).contains("USER_PREFERENCE_POSITIVE_COLOR");
                });
    }

    @Test
    void supplementsAFullButHomogeneousVectorPageForBroadBottoms() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        List<FashionReferenceLook> blackShorts = java.util.stream.LongStream.rangeClosed(1, 4)
                .mapToObj(id -> look(id, "shorts-" + id,
                        bottomGarment(id, 1, "黑色宽松短裤", "SHORTS"))).toList();
        FashionReferenceLook jeans = look(5L, "jeans",
                bottomGarment(5L, 1, "蓝色牛仔裤", "JEANS"));
        FashionReferenceLook casual = look(6L, "casual",
                bottomGarment(6L, 1, "白色休闲裤", "CASUAL_PANTS"));
        when(jeans.garments().getFirst().colorPrimary()).thenReturn("BLUE");
        when(casual.garments().getFirst().colorPrimary()).thenReturn("WHITE");
        List<SemanticReferenceGarmentMatch> vectorPage = java.util.stream.IntStream.range(0, 4)
                .mapToObj(index -> new SemanticReferenceGarmentMatch(blackShorts.get(index),
                        blackShorts.get(index).garments().getFirst(), 0.99d - index * 0.01d))
                .toList();
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(vectorPage);
        when(references.searchHard(any(), anyInt())).thenReturn(List.of(jeans, casual));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        var result = service.searchWithDiagnostics(new FashionProductSearch(
                "搭配这件上衣", "BOTTOM", null, null, null, null, null, null, 4));

        assertThat(result.structuredPoolHits()).isPositive();
        assertThat(result.candidates()).hasSize(4);
        assertThat(result.candidates().stream().map(FashionExternalCandidate::subCategoryCode).distinct())
                .contains("SHORTS", "JEANS", "CASUAL_PANTS");
        assertThat(result.candidates().stream().map(FashionExternalCandidate::displayName))
                .contains("蓝色牛仔裤", "白色休闲裤");
    }

    @Test
    void treatsGrayShadesAsOneColorWhenDiversifyingBroadTops() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        String[] shades = {"GRAY", "LIGHT_GRAY", "DARK_GRAY", "CHARCOAL"};
        String[] subtypes = {"T_SHIRT", "KNIT_TOP", "HOODIE", "POLO"};
        List<FashionReferenceLook> grayLooks = new java.util.ArrayList<>();
        for (int index = 0; index < shades.length; index++) {
            long id = index + 1L;
            FashionReferenceLook look = look(id, "gray-" + id,
                    garment(id, 1, "灰色上衣" + id));
            when(look.garments().getFirst().colorPrimary()).thenReturn(shades[index]);
            when(look.garments().getFirst().subCategoryCode()).thenReturn(subtypes[index]);
            grayLooks.add(look);
        }
        FashionReferenceLook white = look(5L, "white", garment(5L, 1, "白色上衣"));
        FashionReferenceLook black = look(6L, "black", garment(6L, 1, "黑色上衣"));
        when(white.garments().getFirst().colorPrimary()).thenReturn("WHITE");
        when(black.garments().getFirst().colorPrimary()).thenReturn("BLACK");
        List<SemanticReferenceGarmentMatch> grayVectorPage =
                java.util.stream.IntStream.range(0, grayLooks.size())
                        .mapToObj(index -> new SemanticReferenceGarmentMatch(
                                grayLooks.get(index), grayLooks.get(index).garments().getFirst(),
                                0.99d - index * 0.01d))
                        .toList();
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(grayVectorPage);
        when(references.searchHard(any(), anyInt())).thenReturn(List.of(white, black));

        FashionDatasetSearchResult result = new FashionDatasetCandidateService(references, provider)
                .searchWithSemanticQuery(new FashionProductSearch(
                        "", "TOP", null, null, null, null, null, null, 4),
                        "搭配这条裤子");

        assertThat(result.usedStructuredPool()).isTrue();
        assertThat(result.candidates()).hasSize(4);
        assertThat(result.candidates()).extracting(FashionExternalCandidate::colorPrimary)
                .contains("WHITE", "BLACK");
    }

    @Test
    void reranksSoftStyleEvidenceWithoutFilteringTheHigherVectorCandidate() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        FashionReferenceLook minimalLook = look(40L, "look-40", garment(40L, 1, "简约上衣"));
        FashionReferenceLook retroLook = look(41L, "look-41", garment(41L, 1, "复古上衣"));
        FashionReferenceGarment minimal = minimalLook.garments().getFirst();
        FashionReferenceGarment retro = retroLook.garments().getFirst();
        when(minimal.styleTags()).thenReturn(List.of("MINIMAL"));
        when(retro.styleTags()).thenReturn(List.of("RETRO"));
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(minimalLook, minimal, 0.80d),
                new SemanticReferenceGarmentMatch(retroLook, retro, 0.75d)));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        FashionDatasetSearchResult result = service.searchWithDiagnostics(new FashionProductSearch(
                "上衣", "TOP", null, "复古", null, null, null, null, 2));

        assertThat(result.candidates()).extracting(FashionExternalCandidate::candidateCode)
                .containsExactly("DATASET-look-41-1", "DATASET-look-40-1");
        assertThat(result.retrievalEvidence()).anySatisfy(evidence -> {
            if (evidence.candidateCode().equals("DATASET-look-41-1")) {
                assertThat(evidence.scoreBreakdown().styleContribution()).isPositive();
                assertThat(evidence.scoreBreakdown().signals()).contains("STYLE_MATCH");
            }
        });
        assertThat(result.retrievalEvidence()).filteredOn(evidence ->
                        evidence.candidateCode().equals("DATASET-look-40-1"))
                .singleElement().satisfies(evidence -> {
                    assertThat(evidence.hardMatched()).isTrue();
                    assertThat(evidence.scoreBreakdown().styleContribution()).isNegative();
                    assertThat(evidence.scoreBreakdown().signals()).contains("STYLE_CONFLICT");
                });
    }

    @Test
    void demotesKnownSoftColorConflictBelowMatchingOffWhiteCandidate() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        FashionReferenceLook blackLook = look(42L, "look-42",
                bottomGarment(42L, 1, "黑色直筒牛仔裤", "JEANS"));
        FashionReferenceLook offWhiteLook = look(43L, "look-43",
                bottomGarment(43L, 1, "米白色直筒长裤", "TROUSERS"));
        FashionReferenceGarment black = blackLook.garments().getFirst();
        FashionReferenceGarment offWhite = offWhiteLook.garments().getFirst();
        when(black.colorPrimary()).thenReturn("BLACK");
        when(offWhite.colorPrimary()).thenReturn("OFF_WHITE");
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(blackLook, black, 0.90d),
                new SemanticReferenceGarmentMatch(offWhiteLook, offWhite, 0.75d)));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        var softOffWhite = new com.example.ykdsummer.fashion.domain.ColorConstraint(
                "BOTTOM", "OFF_WHITE",
                com.example.ykdsummer.fashion.domain.ColorConstraint.Operation.INCLUDE,
                com.example.ykdsummer.fashion.domain.ColorConstraint.Strength.SOFT,
                com.example.ykdsummer.fashion.domain.ColorConstraint.MatchScope.SHADE,
                com.example.ykdsummer.fashion.domain.ColorConstraint.Coverage.PRIMARY,
                com.example.ykdsummer.fashion.domain.ColorConstraint.Lifetime.TARGET,
                "米白色", com.example.ykdsummer.fashion.domain.ColorConstraint.Requirement.PREFERRED,
                false, List.of(), "", "");
        FashionDatasetSearchResult result;
        try (var colorScope = EffectiveColorContext.open(new EffectiveColorPolicy(List.of(softOffWhite)))) {
            result = service.searchWithDiagnostics(new FashionProductSearch(
                    "米白色直筒长裤", "BOTTOM", null, null, null, null, null, null, 2));
        }

        assertThat(result.candidates()).extracting(FashionExternalCandidate::candidateCode)
                .containsExactly("DATASET-look-43-1", "DATASET-look-42-1");
        assertThat(result.retrievalEvidence()).filteredOn(value ->
                        value.candidateCode().equals("DATASET-look-43-1"))
                .singleElement().satisfies(value ->
                        assertThat(value.scoreBreakdown().preferenceContribution()).isGreaterThan(0.20d));
        assertThat(result.retrievalEvidence()).filteredOn(value ->
                        value.candidateCode().equals("DATASET-look-42-1"))
                .singleElement().satisfies(value ->
                        assertThat(value.scoreBreakdown().preferenceContribution()).isEqualTo(0d));
    }

    @Test
    void ranksLightThenUnknownThenMediumThenHeavyWithoutFilteringSoftThickness() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        FashionReferenceLook lightLook = look(44L, "look-44", garment(44L, 1, "轻薄外套"));
        FashionReferenceLook unknownLook = look(45L, "look-45", garment(45L, 1, "厚薄未知外套"));
        FashionReferenceLook mediumLook = look(46L, "look-46", garment(46L, 1, "普通外套"));
        FashionReferenceLook heavyLook = look(47L, "look-47", garment(47L, 1, "厚实外套"));
        FashionReferenceGarment light = lightLook.garments().getFirst();
        FashionReferenceGarment unknown = unknownLook.garments().getFirst();
        FashionReferenceGarment medium = mediumLook.garments().getFirst();
        FashionReferenceGarment heavy = heavyLook.garments().getFirst();
        when(light.categoryCode()).thenReturn("OUTERWEAR");
        when(unknown.categoryCode()).thenReturn("OUTERWEAR");
        when(medium.categoryCode()).thenReturn("OUTERWEAR");
        when(heavy.categoryCode()).thenReturn("OUTERWEAR");
        when(light.subCategoryCode()).thenReturn("WINDBREAKER");
        when(unknown.subCategoryCode()).thenReturn("CARDIGAN");
        when(medium.subCategoryCode()).thenReturn("JACKET");
        when(heavy.subCategoryCode()).thenReturn("COAT");
        when(light.thicknessCode()).thenReturn("LIGHT");
        when(unknown.thicknessCode()).thenReturn("UNKNOWN");
        when(medium.thicknessCode()).thenReturn("MEDIUM");
        when(heavy.thicknessCode()).thenReturn("HEAVY");
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(heavyLook, heavy, 0.88d),
                new SemanticReferenceGarmentMatch(mediumLook, medium, 0.84d),
                new SemanticReferenceGarmentMatch(unknownLook, unknown, 0.81d),
                new SemanticReferenceGarmentMatch(lightLook, light, 0.79d)));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        FashionDatasetSearchResult result = service.searchWithDiagnostics(new FashionProductSearch(
                "薄外套", "OUTERWEAR", null, null, null, null, null, null, 4));

        assertThat(result.candidates()).extracting(FashionExternalCandidate::candidateCode)
                .containsExactly("DATASET-look-44-1", "DATASET-look-45-1",
                        "DATASET-look-46-1", "DATASET-look-47-1");
        assertThat(result.retrievalEvidence()).filteredOn(value ->
                        value.candidateCode().equals("DATASET-look-44-1"))
                .singleElement().satisfies(value -> {
                    assertThat(value.scoreBreakdown().fabricContribution()).isEqualTo(0.08d);
                    assertThat(value.scoreBreakdown().signals()).contains("THICKNESS_EXACT");
                });
        assertThat(result.retrievalEvidence()).filteredOn(value ->
                        value.candidateCode().equals("DATASET-look-45-1"))
                .singleElement().satisfies(value -> {
                    assertThat(value.scoreBreakdown().fabricContribution()).isEqualTo(-0.015d);
                    assertThat(value.scoreBreakdown().signals()).contains("THICKNESS_UNKNOWN");
                });
        assertThat(result.retrievalEvidence()).filteredOn(value ->
                        value.candidateCode().equals("DATASET-look-46-1"))
                .singleElement().satisfies(value ->
                        assertThat(value.scoreBreakdown().fabricContribution()).isEqualTo(-0.08d));
        assertThat(result.retrievalEvidence()).filteredOn(value ->
                        value.candidateCode().equals("DATASET-look-47-1"))
                .singleElement().satisfies(value ->
                        assertThat(value.scoreBreakdown().fabricContribution()).isEqualTo(-0.16d));
    }

    @Test
    void demotesKnownFitConflictWithoutRemovingTheCandidate() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        FashionReferenceLook regularLook = look(48L, "look-48", garment(48L, 1, "普通版型户外外套"));
        FashionReferenceLook relaxedLook = look(49L, "look-49", garment(49L, 1, "宽松户外外套"));
        FashionReferenceGarment regular = regularLook.garments().getFirst();
        FashionReferenceGarment relaxed = relaxedLook.garments().getFirst();
        when(regular.categoryCode()).thenReturn("OUTERWEAR");
        when(relaxed.categoryCode()).thenReturn("OUTERWEAR");
        when(regular.subCategoryCode()).thenReturn("JACKET");
        when(relaxed.subCategoryCode()).thenReturn("WINDBREAKER");
        when(regular.fitCode()).thenReturn("REGULAR");
        when(relaxed.fitCode()).thenReturn("RELAXED");
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(regularLook, regular, 0.84d),
                new SemanticReferenceGarmentMatch(relaxedLook, relaxed, 0.75d)));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        FashionDatasetSearchResult result = service.searchWithDiagnostics(new FashionProductSearch(
                "宽松户外外套", "OUTERWEAR", null, null, null, null, null, null, 2));

        assertThat(result.candidates()).extracting(FashionExternalCandidate::candidateCode)
                .containsExactly("DATASET-look-49-1", "DATASET-look-48-1");
        assertThat(result.retrievalEvidence()).filteredOn(value ->
                        value.candidateCode().equals("DATASET-look-48-1"))
                .singleElement().satisfies(value -> {
                    assertThat(value.hardMatched()).isTrue();
                    assertThat(value.scoreBreakdown().fitContribution()).isEqualTo(-0.06d);
                    assertThat(value.scoreBreakdown().signals()).contains("FIT_CONFLICT");
                });
    }

    @Test
    void ranksSportShortsAboveHigherVectorDenimForAnExplicitSportRequest() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        FashionReferenceLook denimLook = look(60L, "look-60",
                bottomGarment(60L, 1, "灰色牛仔短裤", "DENIM_SHORTS"));
        FashionReferenceLook sportLook = look(61L, "look-61",
                bottomGarment(61L, 1, "灰色运动短裤", "SHORTS"));
        FashionReferenceGarment denim = denimLook.garments().getFirst();
        FashionReferenceGarment sport = sportLook.garments().getFirst();
        when(denim.colorPrimary()).thenReturn("GRAY");
        when(sport.colorPrimary()).thenReturn("GRAY");
        when(denim.styleTags()).thenReturn(List.of("STREET"));
        when(sport.styleTags()).thenReturn(List.of("ATHLEISURE"));
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(denimLook, denim, 0.86d),
                new SemanticReferenceGarmentMatch(sportLook, sport, 0.79d)));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        FashionDatasetSearchResult result = service.searchWithDiagnostics(new FashionProductSearch(
                "灰色运动短裤", "BOTTOM", null, null, null, null, null, null, 2));

        assertThat(result.candidates()).extracting(FashionExternalCandidate::candidateCode)
                .containsExactly("DATASET-look-61-1", "DATASET-look-60-1");
        assertThat(result.retrievalEvidence()).filteredOn(value ->
                        value.candidateCode().equals("DATASET-look-60-1"))
                .singleElement().satisfies(value -> {
                    assertThat(value.hardMatched()).isTrue();
                    assertThat(value.scoreBreakdown().styleContribution()).isNegative();
                    assertThat(value.scoreBreakdown().signals()).contains("STYLE_CONFLICT");
                });
    }

    @Test
    void penalizesARepeatedLookWithoutRemovingItsCandidateFromDiagnostics() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        FashionReferenceGarment first = garment(50L, 1, "同套装上衣一");
        FashionReferenceGarment second = garment(50L, 2, "同套装上衣二");
        FashionReferenceLook sharedLook = mock(FashionReferenceLook.class);
        when(sharedLook.id()).thenReturn(50L);
        when(sharedLook.referenceCode()).thenReturn("look-50");
        when(sharedLook.garments()).thenReturn(List.of(first, second));
        FashionReferenceLook distinctLook = look(51L, "look-51", garment(51L, 1, "独立套装上衣"));
        FashionReferenceGarment distinct = distinctLook.garments().getFirst();
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(sharedLook, first, 0.99d),
                new SemanticReferenceGarmentMatch(sharedLook, second, 0.96d),
                new SemanticReferenceGarmentMatch(distinctLook, distinct, 0.90d)));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        FashionDatasetSearchResult result = service.searchWithDiagnostics(new FashionProductSearch(
                "上衣", "TOP", null, null, null, null, null, null, 3));

        assertThat(result.candidates()).extracting(FashionExternalCandidate::candidateCode)
                .containsExactly("DATASET-look-50-1", "DATASET-look-51-1", "DATASET-look-50-2");
        assertThat(result.retrievalEvidence()).filteredOn(evidence ->
                        evidence.candidateCode().equals("DATASET-look-50-2"))
                .allSatisfy(evidence -> {
                    assertThat(evidence.scoreBreakdown().duplicatePenalty()).isNegative();
                    assertThat(evidence.scoreBreakdown().signals()).contains("DUPLICATE_LOOK_PENALTY");
                });
    }

    @Test
    void labelsUnavailableSemanticRetrievalBeforeUsingStructuredFallback() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        FashionReferenceLook fallbackLook = look(52L, "look-52", garment(52L, 1, "结构化上衣"));
        when(semantic.searchQualifiedGarments(anyString(), any(), anyInt())).thenReturn(
                new FashionReferenceSemanticSearchService.GarmentSearchResult(List.of(), List.of(), 0, false));
        when(references.searchHard(any(), anyInt())).thenReturn(List.of(fallbackLook));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        FashionDatasetSearchResult result = service.searchWithDiagnostics(new FashionProductSearch(
                "上衣", "TOP", null, null, null, null, null, null, 2));

        assertThat(result.semanticAvailable()).isFalse();
        assertThat(result.usedStructuredPool()).isTrue();
        assertThat(result.candidates()).singleElement()
                .satisfies(candidate -> assertThat(candidate.retrievalChannel()).isEqualTo("STRUCTURED_FALLBACK"));
        assertThat(result.retrievalEvidence()).singleElement()
                .satisfies(evidence -> assertThat(evidence.retrievalChannel()).isEqualTo("STRUCTURED_ATTRIBUTE"));
    }

    @Test
    void removesSiblingFamilyHitsAfterSemanticAndStructuredMerging() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        when(references.search(any(), anyInt())).thenReturn(List.of());

        FashionReferenceLook outerLook = look(14L, "look-14", bottomGarment(14L, 1, "外套", "JACKET"));
        FashionReferenceGarment outerGarment = outerLook.garments().getFirst();
        when(outerGarment.categoryCode()).thenReturn("OUTERWEAR");
        when(semantic.searchGarments(anyString(), any(), anyInt()))
                .thenReturn(List.of(new SemanticReferenceGarmentMatch(outerLook, outerGarment, 0.99d)));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        var result = service.search(new FashionProductSearch("白色短袖上衣", "TOP", null, null, null, null, null, null, 3));

        assertThat(result).isEmpty();
    }

    @Test
    void promotesExactSubcategoryAndColorFromKeywordIntoHardCriteria() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of());
        when(references.search(any(), anyInt())).thenReturn(List.of());

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        service.search(new FashionProductSearch("白色休闲T恤", "TOP", "WHITE", null, null, null, null, null, 5));

        ArgumentCaptor<WardrobeSearchCriteria> criteria = ArgumentCaptor.forClass(WardrobeSearchCriteria.class);
        org.mockito.Mockito.verify(semantic).searchGarments(anyString(), criteria.capture(), anyInt());
        assertThat(criteria.getValue().categoryCodes()).containsExactly("T_SHIRT");
        assertThat(criteria.getValue().color()).isEqualTo("WHITE");
    }

    @Test
    void keepsExactJeansResultsOutOfTheDenimShortsFamily() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        when(references.search(any(), anyInt())).thenReturn(List.of());

        FashionReferenceLook shorts = look(15L, "look-15", bottomGarment(15L, 1, "蓝色牛仔短裤", "DENIM_SHORTS"));
        FashionReferenceLook jeans = look(16L, "look-16", bottomGarment(16L, 1, "蓝色牛仔裤", "JEANS"));
        FashionReferenceGarment shortsGarment = shorts.garments().getFirst();
        FashionReferenceGarment jeansGarment = jeans.garments().getFirst();
        when(shortsGarment.colorPrimary()).thenReturn("BLUE");
        when(jeansGarment.colorPrimary()).thenReturn("BLUE");
        when(shortsGarment.materialTags()).thenReturn(List.of("DENIM"));
        when(jeansGarment.materialTags()).thenReturn(List.of("DENIM"));
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(shorts, shortsGarment, 0.99d),
                new SemanticReferenceGarmentMatch(jeans, jeansGarment, 0.90d)));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        var result = service.search(new FashionProductSearch("蓝色牛仔裤", "BOTTOM", null, null, null, null, null, null, 2));

        assertThat(result).extracting(FashionExternalCandidate::subCategoryCode)
                .containsExactly("JEANS");
    }

    @Test
    void appliesPatternAndDarkToneAsHardFiltersAfterSemanticRetrieval() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        when(references.search(any(), anyInt())).thenReturn(List.of());

        FashionReferenceLook plaidLook = look(17L, "look-17", garment(17L, 1, "藏青格纹衬衫"));
        FashionReferenceGarment plaid = plaidLook.garments().getFirst();
        when(plaid.categoryCode()).thenReturn("TOP");
        when(plaid.subCategoryCode()).thenReturn("SHIRT");
        when(plaid.colorPrimary()).thenReturn("NAVY");
        when(plaid.patternCode()).thenReturn("PLAID");

        FashionReferenceLook solidLook = look(18L, "look-18", garment(18L, 1, "浅灰纯色衬衫"));
        FashionReferenceGarment solid = solidLook.garments().getFirst();
        when(solid.categoryCode()).thenReturn("TOP");
        when(solid.subCategoryCode()).thenReturn("SHIRT");
        when(solid.colorPrimary()).thenReturn("LIGHT_GRAY");
        when(solid.patternCode()).thenReturn("SOLID");

        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(plaidLook, plaid, 0.82d),
                new SemanticReferenceGarmentMatch(solidLook, solid, 0.99d)));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        var result = service.search(new FashionProductSearch("深色格纹衬衫", "TOP", null, null, null, null, null, null, 2));

        assertThat(result).extracting(FashionExternalCandidate::candidateCode)
                .containsExactly("DATASET-look-17-1");
        ArgumentCaptor<String> query = ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(semantic).searchGarments(query.capture(), any(), anyInt());
        assertThat(query.getValue()).contains("格纹");
    }

    @Test
    void returnsAColorRelaxedCandidateOnlyAfterExplicitApproval() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        when(references.search(any(), anyInt())).thenReturn(List.of());

        FashionReferenceLook look = look(22L, "look-22", garment(22L, 1, "灰色短袖"));
        FashionReferenceGarment garment = look.garments().getFirst();
        when(garment.colorPrimary()).thenReturn("GRAY");
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(look, garment, 0.91d)));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        var result = service.searchWithDiagnostics(new FashionProductSearch(
                "黑色短袖", "TOP", "BLACK", null, null, null, null, null, null, 2,
                com.example.ykdsummer.fashion.domain.FashionSearchExclusions.empty(),
                java.util.Set.of(FashionSearchRelaxations.COLOR_TONE)));

        assertThat(result.candidates()).hasSize(1);
        assertThat(result.candidates().getFirst().colorPrimary()).isEqualTo("GRAY");
        assertThat(result.relaxedMatched()).isEqualTo(1);
        assertThat(result.retrievalEvidence()).anyMatch(evidence ->
                evidence.matchMode().equals("RELAXED_COLOR") && !evidence.hardMatched());
    }

    @Test
    void doesNotReturnTheSameNearColorWithoutExplicitApproval() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        when(references.search(any(), anyInt())).thenReturn(List.of());

        FashionReferenceLook look = look(23L, "look-23", garment(23L, 1, "灰色短袖"));
        FashionReferenceGarment garment = look.garments().getFirst();
        when(garment.colorPrimary()).thenReturn("GRAY");
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(look, garment, 0.91d)));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);

        assertThat(service.search(new FashionProductSearch(
                "黑色短袖", "TOP", "BLACK", null, null, null, null, null, 2))).isEmpty();
    }

    @Test
    void rejectsKnownShortSleevesForAnExplicitLongSleeveQuery() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        when(references.search(any(), anyInt())).thenReturn(List.of());
        FashionReferenceLook shortLook = look(30L, "look-30", garment(30L, 1, "白色短袖衬衫"));
        FashionReferenceLook longLook = look(31L, "look-31", garment(31L, 1, "白色长袖衬衫"));
        FashionReferenceGarment shortSleeve = shortLook.garments().getFirst();
        FashionReferenceGarment longSleeve = longLook.garments().getFirst();
        when(shortSleeve.subCategoryCode()).thenReturn("SHIRT");
        when(longSleeve.subCategoryCode()).thenReturn("SHIRT");
        when(shortSleeve.colorPrimary()).thenReturn("WHITE");
        when(longSleeve.colorPrimary()).thenReturn("WHITE");
        when(shortSleeve.sleeveCode()).thenReturn("SHORT_SLEEVE");
        when(longSleeve.sleeveCode()).thenReturn("LONG_SLEEVE");
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(shortLook, shortSleeve, 0.99d),
                new SemanticReferenceGarmentMatch(longLook, longSleeve, 0.90d)));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        var result = service.searchWithDiagnostics(new FashionProductSearch(
                "白色长袖衬衫", "TOP", null, null, null, null, null, null, 3));

        assertThat(result.candidates()).extracting(FashionExternalCandidate::candidateCode)
                .containsExactly("DATASET-look-31-1");
        assertThat(result.retrievalEvidence()).filteredOn(evidence ->
                        evidence.candidateCode().equals("DATASET-look-30-1"))
                .allSatisfy(evidence -> assertThat(evidence.filterReason()).isEqualTo("SLEEVE_MISMATCH"));
    }

    @Test
    void excludesKnownHoodedCandidatesButRetainsUnknownCollarFacts() {
        FashionReferenceService references = mock(FashionReferenceService.class);
        FashionReferenceSemanticSearchService semantic = mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(semantic);
        when(references.search(any(), anyInt())).thenReturn(List.of());
        FashionReferenceLook hoodLook = look(32L, "look-32", garment(32L, 1, "黑色连帽卫衣"));
        FashionReferenceLook unknownLook = look(33L, "look-33", garment(33L, 1, "黑色卫衣"));
        FashionReferenceGarment hooded = hoodLook.garments().getFirst();
        FashionReferenceGarment unknown = unknownLook.garments().getFirst();
        when(hooded.subCategoryCode()).thenReturn("HOODIE");
        when(unknown.subCategoryCode()).thenReturn("SWEATSHIRT");
        when(hooded.colorPrimary()).thenReturn("BLACK");
        when(unknown.colorPrimary()).thenReturn("BLACK");
        when(hooded.collarCode()).thenReturn("HOODED");
        when(unknown.collarCode()).thenReturn("UNKNOWN");
        when(semantic.searchGarments(anyString(), any(), anyInt())).thenReturn(List.of(
                new SemanticReferenceGarmentMatch(hoodLook, hooded, 0.99d),
                new SemanticReferenceGarmentMatch(unknownLook, unknown, 0.88d)));

        FashionDatasetCandidateService service = new FashionDatasetCandidateService(references, provider);
        var result = service.searchWithDiagnostics(new FashionProductSearch(
                "不要连帽的黑色卫衣", "TOP", null, null, null, null, null, null, 3));

        assertThat(result.candidates()).extracting(FashionExternalCandidate::candidateCode)
                .containsExactly("DATASET-look-33-1");
        assertThat(result.retrievalEvidence()).filteredOn(evidence ->
                        evidence.candidateCode().equals("DATASET-look-32-1"))
                .allSatisfy(evidence -> assertThat(evidence.filterReason()).isEqualTo("EXCLUDED_COLLAR"));
    }

    @Test void stylingRefreshExcludesSeenBeforePageTruncationAndDoesNotInvokeGatewayExperts() {
        var references=mock(FashionReferenceService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider=mock(ObjectProvider.class);
        var seen=look(81,"seen",garment(81,1,"已经看过的上衣"));
        var fresh=look(82,"fresh",garment(82,1,"新的上衣"));
        when(references.searchHard(any(),anyInt())).thenReturn(List.of(seen,fresh));
        var service=new FashionDatasetCandidateService(references,provider);
        var experts=mock(com.example.ykdsummer.ai.service.AgentExpertCoordinator.class);service.setExpertCoordinator(experts);
        var result=service.searchForStyling(new FashionProductSearch(null,"TOP",null,null,null,null,null,null,1),
            "搭配裤子的上衣",List.of(),java.util.Set.of("DATASET-seen-1"));
        assertThat(result.candidates()).extracting(FashionExternalCandidate::candidateCode).containsExactly("DATASET-fresh-1");
        verifyNoInteractions(experts);
    }

    @Test void dialogueStylingPreservesRequestedPageSizeAndUsesTheSharedService() {
        var references=mock(FashionReferenceService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider=mock(ObjectProvider.class);
        var looks=java.util.stream.IntStream.range(0,8).mapToObj(i->look(90+i,"look-"+i,garment(90+i,1,"真实上衣"+i))).toList();
        when(references.searchHard(any(),anyInt())).thenReturn(looks);
        var service=new FashionDatasetCandidateService(references,provider);
        var request=new FashionProductSearch(null,"TOP",null,null,null,null,null,null,8);
        var original=service.searchForStyling(request,"找上衣",List.of()).candidates();assertThat(original).hasSize(8);
        var shared=mock(StylingRecommendationService.class);service.setStylingRecommendations(shared);
        var experts=mock(com.example.ykdsummer.ai.service.AgentExpertCoordinator.class);service.setExpertCoordinator(experts);
        var ranked=new java.util.ArrayList<>(original.subList(0,6));java.util.Collections.reverse(ranked);
        when(shared.rank(anyString(),anyString(),anyString(),anyString(),anyString(),any(),any(),any(),any(),any(),any(),anyInt())).thenReturn(ranked);
        var intent=new com.example.ykdsummer.ai.orchestration.AgentExpertContract.Intent("SEARCH","EXTERNAL_CANDIDATE","TOP",
            new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode(),java.util.Set.of());
        com.example.ykdsummer.ai.orchestration.AgentSessionContext.set("user","session","");
        try(var scope=com.example.ykdsummer.ai.orchestration.AgentExpertContext.suspend()) {
            com.example.ykdsummer.ai.orchestration.AgentExpertContext.set(intent);
            var result=service.searchWithDiagnostics(request);
            assertThat(result.candidates()).hasSize(8).containsExactlyElementsOf(java.util.stream.Stream.concat(ranked.stream(),original.subList(6,8).stream()).toList());
            verifyNoInteractions(experts);
        }finally{com.example.ykdsummer.ai.orchestration.AgentSessionContext.clear();}
    }


    @Test void refreshFindsNewCandidateBeyondTheOldSupplementCap() {
        var references=mock(FashionReferenceService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider=mock(ObjectProvider.class);
        var pool=new java.util.ArrayList<FashionReferenceLook>();var seen=new java.util.HashSet<String>();
        for(int i=1;i<=151;i++){pool.add(look(i,"refresh-"+i,garment(i,1,"上衣"+i)));if(i<=150)seen.add("DATASET-refresh-"+i+"-1");}
        when(references.searchHard(any(),anyInt())).thenReturn(pool);
        var result=new FashionDatasetCandidateService(references,provider).searchForStyling(
            new FashionProductSearch(null,"T_SHIRT",null,null,null,null,null,null,20),"上衣",List.of(),seen);
        assertThat(result.candidates()).extracting(FashionExternalCandidate::candidateCode).containsExactly("DATASET-refresh-151-1");
    }
    @Test void strongBluePreferenceRejectsNavyWithoutRelyingOnAnExpert() {
        var references=mock(FashionReferenceService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider=mock(ObjectProvider.class);
        var g=garment(1,1,"藏蓝衬衫");when(g.colorPrimary()).thenReturn("NAVY");when(g.subCategoryCode()).thenReturn("SHIRT");
        var navyLook=look(1,"navy",g);
        when(references.searchHard(any(),anyInt())).thenReturn(List.of(navyLook));
        var preference=new com.example.ykdsummer.fashion.domain.FashionUserPreference(1,"COLOR","BLUE","NEGATIVE",
            java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,"USER_DECLARED","",null,null,"CATEGORY","SHIRT",1);
        var result=new FashionDatasetCandidateService(references,provider).searchForStyling(
            new FashionProductSearch(null,"TOP",null,null,null,null,null,null,6),"上衣",List.of(preference));
        assertThat(result.candidates()).isEmpty();
    }
    @Test void imageEligibilityBeforeRankingRecoversCandidatesAfterTwentyMissingImages() {
        var references=mock(FashionReferenceService.class);var semantic=mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider=mock(ObjectProvider.class);when(provider.getIfAvailable()).thenReturn(semantic);
        var lane=new java.util.ArrayList<SemanticReferenceGarmentMatch>();
        for(int i=1;i<=26;i++){var g=garment(i,1,"上衣"+i);when(g.cutoutSha256()).thenReturn(String.format("%064x",i));
            var l=look(i,"image-"+i,g);when(references.activeById((long)i)).thenReturn(java.util.Optional.of(l));
            if(i>20)when(references.garmentImage("img_"+i,1)).thenReturn(java.util.Optional.of(new byte[]{1}));
            lane.add(new SemanticReferenceGarmentMatch(l,g,i<=20?.99:.30));}
        when(semantic.searchQualifiedGarments(anyString(),any(),anyInt())).thenReturn(new FashionReferenceSemanticSearchService.GarmentSearchResult(lane,lane,26,true));
        var service=new FashionDatasetCandidateService(references,provider);
        try(var gate=VisualRecommendationContext.constrain(service::hasDeliverableImage)) {
            var result=service.searchForStyling(new FashionProductSearch(null,"TOP",null,null,null,null,null,null,20),"上衣",List.of());
            assertThat(result.candidates()).hasSize(6).allSatisfy(c->assertThat(service.image(c)).isPresent());
        }
    }
    @Test void stableIdentityResolvesOldCandidatesOutsideTheRecentSnapshot() {
        var references=mock(FashionReferenceService.class);ObjectProvider<FashionReferenceSemanticSearchService> provider=mock(ObjectProvider.class);
        var old=look(9001,"old-look-with-hyphens",garment(9001,3,"旧上衣"));
        when(references.activeByReferenceCode("old-look-with-hyphens")).thenReturn(java.util.Optional.of(old));
        when(references.activeById(9001)).thenReturn(java.util.Optional.of(old));
        when(references.activeByGarmentSha256("a".repeat(64))).thenReturn(List.of(old));
        var service=new FashionDatasetCandidateService(references,provider);
        assertThat(service.findByCandidateCode("DATASET-old-look-with-hyphens-3")).isPresent();
        assertThat(service.findByCandidateCode("DATASET-old-look-with-hyphens-bad")).isEmpty();
        assertThat(service.findBySourceLookId(9001)).hasSize(1);
        assertThat(service.findByImageSha256("a".repeat(64))).hasSize(1);
        verify(references,never()).search(any(),anyInt());
    }

    private static FashionReferenceLook look(long id, String code, FashionReferenceGarment garment) {
        FashionReferenceLook look = mock(FashionReferenceLook.class);
        when(look.id()).thenReturn(id);
        when(look.referenceCode()).thenReturn(code);
        when(look.garments()).thenReturn(List.of(garment));
        return look;
    }

    private static FashionReferenceGarment garment(long lookId, int itemIndex, String name) {
        FashionReferenceGarment garment = mock(FashionReferenceGarment.class);
        when(garment.referenceLookId()).thenReturn(lookId);
        when(garment.itemIndex()).thenReturn(itemIndex);
        when(garment.displayName()).thenReturn(name);
        when(garment.attributesJson()).thenReturn("{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}");
        when(garment.categoryCode()).thenReturn("TOP");
        when(garment.subCategoryCode()).thenReturn("T_SHIRT");
        when(garment.targetGender()).thenReturn("UNISEX");
        when(garment.colorPrimary()).thenReturn("GRAY");
        when(garment.fitCode()).thenReturn("RELAXED");
        when(garment.patternCode()).thenReturn("SOLID");
        when(garment.sleeveCode()).thenReturn("SHORT_SLEEVE");
        when(garment.collarCode()).thenReturn("NOT_APPLICABLE");
        when(garment.closureCode()).thenReturn("NOT_APPLICABLE");
        when(garment.legShapeCode()).thenReturn("NOT_APPLICABLE");
        when(garment.formalityLevel()).thenReturn(1);
        when(garment.cutoutAssetId()).thenReturn("img_" + lookId);
        when(garment.cutoutAssetVersion()).thenReturn(1);
        when(garment.cutoutAssetMediaType()).thenReturn("image/png");
        when(garment.cutoutSha256()).thenReturn("a".repeat(64));
        return garment;
    }

    private static FashionReferenceGarment bottomGarment(long lookId, int itemIndex, String name, String subCategory) {
        FashionReferenceGarment garment = mock(FashionReferenceGarment.class);
        when(garment.referenceLookId()).thenReturn(lookId);
        when(garment.itemIndex()).thenReturn(itemIndex);
        when(garment.displayName()).thenReturn(name);
        when(garment.attributesJson()).thenReturn("{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}");
        when(garment.categoryCode()).thenReturn("BOTTOM");
        when(garment.subCategoryCode()).thenReturn(subCategory);
        when(garment.targetGender()).thenReturn("UNISEX");
        when(garment.colorPrimary()).thenReturn("BLACK");
        when(garment.fitCode()).thenReturn("RELAXED");
        when(garment.patternCode()).thenReturn("SOLID");
        when(garment.sleeveCode()).thenReturn("NOT_APPLICABLE");
        when(garment.collarCode()).thenReturn("NOT_APPLICABLE");
        when(garment.closureCode()).thenReturn("NOT_APPLICABLE");
        when(garment.legShapeCode()).thenReturn("STRAIGHT");
        when(garment.formalityLevel()).thenReturn(1);
        when(garment.cutoutAssetId()).thenReturn("img_" + lookId);
        when(garment.cutoutAssetVersion()).thenReturn(1);
        when(garment.cutoutAssetMediaType()).thenReturn("image/png");
        when(garment.cutoutSha256()).thenReturn("b".repeat(64));
        return garment;
    }
}
