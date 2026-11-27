package com.example.ykdsummer.fashion.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionDatasetCandidateService;
import com.example.ykdsummer.fashion.application.FashionDatasetSearchResult;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionQueryIntentResolver;
import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class TemporaryGarmentSearchToolsTest {
    @Test void persistedPantsGroupKeepsRealJeansThroughMetadataAndImageDelivery() {
        Fixture f=fixture("user-a","TOP","BLACK","0.96");
        var item=new FashionExternalCandidate("jeans","灰色牛仔裤","BOTTOM","JEANS","","GRAY",List.of(),List.of(),List.of(),List.of(),"","",0,"look",1L,1,.9,"pants-image",1,"image/png","","hash");
        when(f.candidates.searchWithSemanticQuery(any(),anyString())).thenAnswer(call->{
            var g=mock(com.example.ykdsummer.fashion.domain.FashionReferenceGarment.class);
            when(g.categoryCode()).thenReturn("BOTTOM");when(g.subCategoryCode()).thenReturn("JEANS");when(g.colorPrimary()).thenReturn("GRAY");
            when(g.cutoutAssetId()).thenReturn("pants-image");when(g.cutoutAssetVersion()).thenReturn(1);
            assertThat(com.example.ykdsummer.fashion.application.VisualRecommendationContext.accepts(g)).isTrue();
            when(g.subCategoryCode()).thenReturn("SHORTS");
            assertThat(com.example.ykdsummer.fashion.application.VisualRecommendationContext.accepts(g)).isFalse();
            return result(item);
        });
        when(f.candidates.image(item)).thenReturn(java.util.Optional.of(new byte[]{1,2,3}));
        var facts=new com.example.ykdsummer.fashion.application.VisualRecommendationContext.Facts(java.util.Map.of("category","PANTS"),null,false);
        try(var context=com.example.ykdsummer.fashion.application.VisualRecommendationContext.open(new com.example.ykdsummer.fashion.application.VisualRecommendationContext.State(Set.of(),g->true,"",facts))) {
            assertThat(f.tools.searchTemporaryGarmentCandidates(f.referenceId,"COMPANION","BOTTOM",null,"保留本人上衣找裤子",null,null,null,6)).contains("灰色牛仔裤");
        }
        assertThat(f.artifacts.finish()).hasSize(1);verify(f.candidates).image(item);
    }
    @Test void failureMessageDistinguishesFilteredMetadataFromAnActualImageReadFailure() {
        String filtered=TemporaryGarmentSearchTools.deliveryReason(297,0,0,0,false,false);
        assertThat(filtered).isEqualTo("FILTERED_BEFORE_IMAGE_READ");
        assertThat(TemporaryGarmentSearchTools.emptyDeliveryMessage(filtered)).contains("尚未读取候选图片").doesNotContain("商品图片暂时读取失败");
        assertThat(TemporaryGarmentSearchTools.deliveryReason(5,5,5,0,false,false)).isEqualTo("IMAGE_READ_FAILED");
        assertThat(TemporaryGarmentSearchTools.deliveryReason(5,5,0,0,true,false)).isEqualTo("IMAGE_BUDGET_EXHAUSTED");
        assertThat(TemporaryGarmentSearchTools.deliveryReason(0,0,0,0,false,true)).isEqualTo("CATALOG_SCAN_INCOMPLETE");
    }

    static java.util.stream.Stream<String> recognizedPhotoColors(){return com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.shades().keySet().stream();}
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.MethodSource("recognizedPhotoColors")
    void everyConfirmedPhotoShadeCanDriveSimilarRecallWithoutAnExplicitTarget(String color){
        Fixture fixture=fixture("user-a","TOP",color,"0.96");var match=new FashionExternalCandidate("shade","该颜色衬衫","TOP","SHIRT","",color,List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.9,"asset",1,"image/png","","hash");
        when(fixture.candidates.searchWithSemanticQuery(any(),anyString())).thenAnswer(a->{assertThat(com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.code(((FashionProductSearch)a.getArgument(0)).color())).isEqualTo(color);return result(match);});when(fixture.candidates.image(match)).thenReturn(java.util.Optional.of(new byte[]{1}));assertThat(fixture.tools.searchTemporaryGarmentCandidates(fixture.referenceId,"SIMILAR","TOP",null,"找类似款",null,null,null,1)).contains("该颜色衬衫");
    }
    @Test void similarSearchUsesExplicitBlueTargetInsteadOfConfirmedCyanPhotoColor() {
        Fixture fixture=fixture("user-a","TOP","CYAN","0.96");
        var blue=new FashionExternalCandidate("blue","蓝色衬衫","TOP","SHIRT","","BLUE",List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.9,"asset",1,"image/png","","hash");
        when(fixture.candidates.searchWithSemanticQuery(any(),anyString())).thenAnswer(a->{assertThat(((FashionProductSearch)a.getArgument(0)).color()).isEqualTo("BLUE");return result(blue);});when(fixture.candidates.image(blue)).thenReturn(java.util.Optional.of(new byte[]{1}));
        var facts=new com.example.ykdsummer.fashion.application.VisualRecommendationContext.Facts(java.util.Map.of("category","TOP","color","BLUE"),null,false);
        try(var scope=com.example.ykdsummer.fashion.application.VisualRecommendationContext.open(new com.example.ykdsummer.fashion.application.VisualRecommendationContext.State(Set.of(),g->true,"",facts))){assertThat(fixture.tools.searchTemporaryGarmentCandidates(fixture.referenceId,"SIMILAR","TOP",null,"找蓝色类似款",null,null,null,1)).contains("蓝色衬衫");}
    }
    @Test void approvedCyanAlternativeSurvivesPhotoIntentWithoutEarlyImageReads() {
        Fixture fixture=fixture("user-a","BOTTOM","GRAY","0.96");
        var cyan=new FashionExternalCandidate("cyan","青色衬衫","TOP","SHIRT","","CYAN",List.of(),List.of(),List.of(),List.of(),
                "REGULAR","SOLID",0,"LOOK-C",1,1,.9,"cyan-asset",1,"image/png","","hash")
                .withColorMatch(new com.example.ykdsummer.fashion.domain.FashionColorMatch("APPROXIMATE","BLUE","CYAN",
                    "PALETTE_REFERENCE",20d,"青色，与目标蓝色有差别",com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.VERSION));
        when(fixture.candidates.searchWithSemanticQuery(any(),anyString())).thenAnswer(call->{
            var garment=mock(com.example.ykdsummer.fashion.domain.FashionReferenceGarment.class);
            when(garment.categoryCode()).thenReturn("TOP");when(garment.subCategoryCode()).thenReturn("SHIRT");
            when(garment.colorPrimary()).thenReturn("CYAN");when(garment.attributesJson()).thenReturn("{}");
            assertThat(com.example.ykdsummer.fashion.application.VisualRecommendationContext.accepts(garment)).isFalse();
            assertThat(com.example.ykdsummer.fashion.application.VisualRecommendationContext.acceptsApproximate(garment)).isTrue();
            verify(fixture.candidates,never()).hasDeliverableImage(any());
            return result(cyan);
        });
        when(fixture.candidates.image(cyan)).thenReturn(java.util.Optional.of(new byte[]{1}));
        var facts=new com.example.ykdsummer.fashion.application.VisualRecommendationContext.Facts(
                java.util.Map.of("category","TOP","color","BLUE"),null,false);
        try(var scope=com.example.ykdsummer.fashion.application.VisualRecommendationContext.open(
                new com.example.ykdsummer.fashion.application.VisualRecommendationContext.State(Set.of(),g->true,"",facts))) {
            assertThat(fixture.tools.searchTemporaryGarmentCandidates(fixture.referenceId,"COMPANION","TOP","BLUE","蓝色衬衫",null,null,null,1))
                .contains("近似色","青色","蓝色");
        }
        assertThat(fixture.artifacts.finish()).extracting(a->a.assetId()).containsExactly("cyan-asset");
    }
    @Test void persistedPhotoRequirementsFilterBothRetrievalAndPublishedImagesAndRejectAnchorColorLeak() {
        Fixture fixture=fixture("user-a","BOTTOM","BLUE","0.96");
        var yellow=new FashionExternalCandidate("yellow","浅黄衬衫","TOP","SHIRT","","LIGHT_YELLOW",List.of(),List.of(),List.of(),List.of(),
                "REGULAR","SOLID",0,"LOOK-Y",1,1,.9,"yellow-asset",1,"image/png","","hash",List.of(),java.util.Map.of(),
                java.util.Map.of("estimatedHex","#FFF18F","confidence",.95));
        var navy=new FashionExternalCandidate("navy","藏青衬衫","TOP","SHIRT","","NAVY",List.of(),List.of(),List.of(),List.of(),
                "REGULAR","SOLID",0,"LOOK-N",2,1,.9,"navy-asset",1,"image/png","","hash");
        when(fixture.candidates.searchWithSemanticQuery(any(),anyString())).thenAnswer(call->{
            assertThat(((FashionProductSearch)call.getArgument(0)).color()).isEmpty();
            var g=mock(com.example.ykdsummer.fashion.domain.FashionReferenceGarment.class);
            when(g.cutoutAssetId()).thenReturn("available");when(g.cutoutAssetVersion()).thenReturn(1);
            when(g.categoryCode()).thenReturn("TOP");when(g.subCategoryCode()).thenReturn("SHIRT");when(g.fitCode()).thenReturn("REGULAR");
            when(g.attributesJson()).thenReturn("{\"colors\":{\"estimatedHex\":\"#FFF18F\"},\"confidence\":{\"color\":0.95}}");
            when(g.colorPrimary()).thenReturn("NAVY");assertThat(com.example.ykdsummer.fashion.application.VisualRecommendationContext.accepts(g)).isFalse();
            when(g.colorPrimary()).thenReturn("LIGHT_YELLOW");assertThat(com.example.ykdsummer.fashion.application.VisualRecommendationContext.accepts(g)).isTrue();
            return result(yellow,navy);
        });
        when(fixture.candidates.image(yellow)).thenReturn(java.util.Optional.of(new byte[]{1}));
        when(fixture.candidates.image(navy)).thenReturn(java.util.Optional.of(new byte[]{2}));
        var facts=new com.example.ykdsummer.fashion.application.VisualRecommendationContext.Facts(
                java.util.Map.of("category","TOP","palette","LIVELY","fit","REGULAR","intent","青春明快"),null,false);
        try(var scope=com.example.ykdsummer.fashion.application.VisualRecommendationContext.open(
                new com.example.ykdsummer.fashion.application.VisualRecommendationContext.State(Set.of(),g->true,"DAILY",facts))) {
            var response=fixture.tools.searchTemporaryGarmentCandidates(fixture.referenceId,"COMPANION","TOP","BLUE","找上衣",null,null,null,6);
            assertThat(response).contains("浅黄衬衫","不足6件","按实际数量展示").doesNotContain("藏青衬衫");
        }
        assertThat(fixture.artifacts.finish()).extracting(a->a.assetId()).containsExactly("yellow-asset");
    }
    @Test void unverifiableRequirementAsksBeforeSpendingOnCutoutOrRetrieval() {
        Fixture fixture=fixture("user-a","BOTTOM","BLUE","0.96");
        var preparation=mock(com.example.ykdsummer.fashion.application.TemporaryGarmentCutoutPreparationService.class);
        fixture.tools.setPreparation(preparation);
        var facts=new com.example.ykdsummer.fashion.application.VisualRecommendationContext.Facts(
                java.util.Map.of("category","TOP","unverifiable","必须纯棉"),null,false);
        try(var scope=com.example.ykdsummer.fashion.application.VisualRecommendationContext.open(
                new com.example.ykdsummer.fashion.application.VisualRecommendationContext.State(Set.of(),g->true,"",facts))) {
            assertThat(fixture.tools.searchTemporaryGarmentCandidates(fixture.referenceId,"COMPANION","TOP",null,"纯棉",null,null,null,6))
                .contains("无法从图片目录核实","原来的衣物和照片会保留");
        }
        org.mockito.Mockito.verifyNoInteractions(preparation,fixture.candidates);
    }
    @TempDir
    Path tempDir;

    @AfterEach
    void clearSession() {
        AgentSessionContext.clear();
    }

    @Test
    void ownedPhotoUsesSharedStylingStageWithExactAnchorAndRetrievalOnlyOnce() {
        Fixture fixture=fixture("user-a","TOP","BLACK","0.96");
        var shared=mock(com.example.ykdsummer.fashion.application.StylingRecommendationService.class);
        fixture.tools.setStylingRecommendations(shared);
        var first=candidate("第一件真实参考");
        var second=new FashionExternalCandidate("second","第二件真实参考","BOTTOM","TROUSERS","","GRAY",List.of(),List.of(),
            List.of(),List.of(),"REGULAR","SOLID",0,"LOOK-2",2,1,.9,"second-asset",2,"image/png","","hash");
        when(fixture.candidates.searchForStyling(any(),anyString(),any(),any())).thenReturn(result(first,second));
        when(fixture.candidates.image(first)).thenReturn(java.util.Optional.of(new byte[]{1}));
        when(fixture.candidates.image(second)).thenReturn(java.util.Optional.of(new byte[]{2}));
        when(shared.rank(anyString(),anyString(),anyString(),anyString(),anyString(),any(),any(),any(),any(),any(),any(),org.mockito.ArgumentMatchers.anyInt()))
            .thenReturn(List.of(second));
        try(var scope=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open("user-a","journey","op")) {
            fixture.tools.searchTemporaryGarmentCandidates(fixture.referenceId,"COMPANION","BOTTOM",null,
                "找裤子",List.of("黑色"),null,null,1);
        }
        var retained=ArgumentCaptor.forClass(com.example.ykdsummer.ai.orchestration.AgentExpertContract.Candidate.class);
        verify(shared).rank(org.mockito.ArgumentMatchers.eq("user-a"),org.mockito.ArgumentMatchers.eq("op"),
            org.mockito.ArgumentMatchers.eq("TEMPORARY_IMAGE"),org.mockito.ArgumentMatchers.eq("BOTTOM"),anyString(),any(),retained.capture(),
            org.mockito.ArgumentMatchers.eq(List.of(first,second)),org.mockito.ArgumentMatchers.eq(List.of(first)),any(),any(),org.mockito.ArgumentMatchers.eq(1));
        assertThat(retained.getValue().candidateId()).isEqualTo(fixture.referenceId);
        assertThat(retained.getValue().category()).isEqualTo("TOP");assertThat(retained.getValue().assetVersion()).isEqualTo(1);
        verify(fixture.candidates,never()).searchWithSemanticQuery(any(),anyString(),any());
        var attached=fixture.artifacts.finish();assertThat(attached).hasSize(1);
        assertThat(attached.getFirst().assetId()).isEqualTo("second-asset");assertThat(attached.getFirst().version()).isEqualTo(2);
    }

    @Test void companionUsesKnowledgeLaneWithoutMakingAnchorColorATargetFilter() {
        Fixture fixture=fixture("user-a","BOTTOM","GRAY","0.96");
        var shared=mock(com.example.ykdsummer.fashion.application.StylingRecommendationService.class);
        fixture.tools.setStylingRecommendations(shared);
        var item=candidate("真实上衣");
        when(shared.supplementalProductQuery(anyString(),anyString(),anyString(),any(),any()))
            .thenReturn("搭配参考单品：灰色裤子；穿搭参考方向：比较藏蓝上衣");
        when(fixture.candidates.searchForStyling(any(),anyString(),anyString(),any(),any()))
            .thenReturn(result(item));
        when(fixture.candidates.image(item)).thenReturn(java.util.Optional.of(new byte[]{1}));
        when(shared.rank(anyString(),anyString(),anyString(),anyString(),anyString(),any(),any(),any(),any(),any(),any(),org.mockito.ArgumentMatchers.anyInt()))
            .thenReturn(List.of(item));
        fixture.tools.searchTemporaryGarmentCandidates(fixture.referenceId,"COMPANION","TOP",null,"找通勤上衣",null,null,null,1);
        var request=ArgumentCaptor.forClass(FashionProductSearch.class);
        verify(fixture.candidates).searchForStyling(request.capture(),org.mockito.ArgumentMatchers.contains("灰色"),
            org.mockito.ArgumentMatchers.contains("穿搭参考方向"),any(),any());
        assertThat(request.getValue().categoryCode()).isEqualTo("TOP");
        assertThat(request.getValue().color()).isBlank();
        assertThat(fixture.artifacts.finish()).hasSize(1);
    }

    @Test
    void similarSearchUsesConfidentAnchorCategoryAndColorAndAttachesOnlyDatasetImage() {
        Fixture fixture = fixture("user-a", "TOP", "BLACK", "0.93");
        FashionExternalCandidate candidate = candidate("黑色针织上衣");
        when(fixture.candidates.searchWithSemanticQuery(any(), anyString()))
                .thenReturn(result(candidate));
        when(fixture.candidates.image(candidate)).thenReturn(java.util.Optional.of(new byte[]{3, 4}));

        String response = fixture.tools.searchTemporaryGarmentCandidates(
                fixture.referenceId, "SIMILAR", null, null, null,
                null, null, null, 4);

        ArgumentCaptor<FashionProductSearch> request = ArgumentCaptor.forClass(FashionProductSearch.class);
        verify(fixture.candidates).searchWithSemanticQuery(request.capture(), anyString());
        assertThat(request.getValue().categoryCode()).isEqualTo("TOP");
        assertThat(request.getValue().color()).isEqualTo("黑色");
        assertThat(request.getValue().keyword()).isEmpty();
        assertThat(response).contains("平台导入的服装图片数据集", "不是实时在售商品")
                .doesNotContain("KNITWEAR", "BLACK");
        var attached = fixture.artifacts.finish();
        assertThat(attached).hasSize(1);
        assertThat(attached.getFirst().selectionRank()).isEqualTo(1);
        assertThat(attached.getFirst().description()).isEqualTo("黑色针织上衣");
    }
    @Test void photoRetrievalAndExpertUseSameSceneWeatherAndPreferenceEvidence() {
        Fixture fixture=fixture("user-a","TOP","BLACK","0.96");
        var shared=mock(com.example.ykdsummer.fashion.application.StylingRecommendationService.class);fixture.tools.setStylingRecommendations(shared);
        var item=candidate("真实候选");
        when(fixture.candidates.searchForStyling(any(),anyString(),any(),any())).thenAnswer(call->{
            var request=(FashionProductSearch)call.getArgument(0);assertThat(request.occasionTag()).isNull();
            assertThat((String)call.getArgument(1)).contains("COMMUTE");
            var garment=mock(com.example.ykdsummer.fashion.domain.FashionReferenceGarment.class);
            when(garment.cutoutAssetId()).thenReturn("available");when(garment.cutoutAssetVersion()).thenReturn(1);
            when(garment.seasonTags()).thenReturn(List.of("WINTER"));when(garment.colorPrimary()).thenReturn("GRAY");
            // Existing storefront policy displays off-season items with advice instead of silently deleting them.
            assertThat(com.example.ykdsummer.fashion.application.VisualRecommendationContext.accepts(garment)).isTrue();
            assertThat(com.example.ykdsummer.fashion.application.FashionRecommendationPolicy.weatherSuitable(
                com.example.ykdsummer.fashion.application.VisualRecommendationContext.facts().weather(),false,false,garment.seasonTags())).isFalse();
            when(garment.cutoutAssetId()).thenReturn("available");when(garment.cutoutAssetVersion()).thenReturn(1);
            when(garment.seasonTags()).thenReturn(List.of("SUMMER"));
            assertThat(com.example.ykdsummer.fashion.application.VisualRecommendationContext.accepts(garment)).isTrue();
            return result(item);
        });
        when(fixture.candidates.image(item)).thenReturn(java.util.Optional.of(new byte[]{1}));
        when(shared.rank(anyString(),anyString(),anyString(),anyString(),anyString(),any(),any(),any(),any(),any(),any(),org.mockito.ArgumentMatchers.anyInt())).thenReturn(List.of(item));
        var now=java.time.Instant.now();var weather=new com.example.ykdsummer.weather.StoreWeatherPolicy.Snapshot("武汉",30,"晴",now,now,"verified");
        var facts=new com.example.ykdsummer.fashion.application.VisualRecommendationContext.Facts(java.util.Map.of("occasion","COMMUTE","offSeason",false,"layering",false),weather,false);
        try(var preference=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open("user-a","journey","op");
            var context=com.example.ykdsummer.fashion.application.VisualRecommendationContext.open(new com.example.ykdsummer.fashion.application.VisualRecommendationContext.State(Set.of(),
                g->com.example.ykdsummer.fashion.application.FashionRecommendationPolicy.weatherAccepts(weather,false,false,g),"COMMUTE",facts))) {
            fixture.tools.searchTemporaryGarmentCandidates(fixture.referenceId,"COMPANION","BOTTOM",null,"找搭配",null,null,null,1);
            assertThat(com.example.ykdsummer.fashion.application.VisualRecommendationContext.facts()).isEqualTo(facts);
        }
        var frozen=ArgumentCaptor.forClass(com.fasterxml.jackson.databind.JsonNode.class);
        verify(shared).rank(anyString(),anyString(),anyString(),anyString(),org.mockito.ArgumentMatchers.eq("COMMUTE"),frozen.capture(),any(),any(),any(),any(),any(),org.mockito.ArgumentMatchers.eq(1));
        assertThat(frozen.getValue().path("query").path("occasion").asText()).isEqualTo("COMMUTE");
        assertThat(frozen.getValue().path("weather").path("city").asText()).isEqualTo("武汉");
        assertThat(frozen.getValue().path("weather").path("temperature").asInt()).isEqualTo(30);
        assertThat(com.example.ykdsummer.fashion.application.VisualRecommendationContext.active()).isFalse();
    }

    @Test
    void companionSearchDoesNotTurnAnchorColorIntoTargetGarmentHardFilter() {
        Fixture fixture = fixture("user-a", "TOP", "BLACK", "0.96");
        FashionExternalCandidate candidate = candidate("灰色长裤");
        when(fixture.candidates.searchWithSemanticQuery(any(), anyString()))
                .thenReturn(result(candidate));
        when(fixture.candidates.image(candidate)).thenReturn(java.util.Optional.of(new byte[]{8}));

        fixture.tools.searchTemporaryGarmentCandidates(
                fixture.referenceId, "COMPANION", "BOTTOM", "GRAY", "适合日常的裤子",
                List.of("白色"), null, null, 3);

        ArgumentCaptor<FashionProductSearch> request = ArgumentCaptor.forClass(FashionProductSearch.class);
        ArgumentCaptor<String> semanticQuery = ArgumentCaptor.forClass(String.class);
        verify(fixture.candidates).searchWithSemanticQuery(request.capture(), semanticQuery.capture());
        assertThat(request.getValue().categoryCode()).isEqualTo("BOTTOM");
        assertThat(request.getValue().color()).isEqualTo("GRAY");
        assertThat(request.getValue().keyword()).isBlank();
        assertThat(request.getValue().exclusions().colors()).contains("WHITE");
        assertThat(semanticQuery.getValue()).contains("黑色上衣", "适合日常的裤子");
        var resolved = FashionQueryIntentResolver.resolve(request.getValue(), FashionSearchScope.EXTERNAL_CANDIDATE);
        assertThat(resolved.criteria().categoryCodes()).contains("BOTTOM");
        assertThat(resolved.criteria().color()).isEqualTo("GRAY");
        assertThat(resolved.criteria().sleeveCode()).isBlank();
        assertThat(fixture.artifacts.finish()).hasSize(1);
        assertThat(fixture.references.pendingExternalCandidates("user-a"))
                .extracting(TemporaryGarmentReferenceStore.ExternalCandidate::candidateCode)
                .containsExactly(candidate("灰色长裤").candidateCode());
    }

    @Test
    void companionSearchDoesNotParseAnchorAppearanceFromTheSemanticQueryAsHardFilters() {
        Fixture fixture = fixture("user-a", "TOP", "BLACK", "0.96");
        String requestWithAnchorAppearance = "给图里这件黑色短袖Polo衫找条裤子，从外部商品候选里找";
        when(fixture.candidates.searchWithSemanticQuery(any(), anyString())).thenReturn(result());

        fixture.tools.searchTemporaryGarmentCandidates(
                fixture.referenceId, "COMPANION", "BOTTOM", null, requestWithAnchorAppearance,
                null, null, null, 4);

        ArgumentCaptor<FashionProductSearch> request = ArgumentCaptor.forClass(FashionProductSearch.class);
        ArgumentCaptor<String> semanticQuery = ArgumentCaptor.forClass(String.class);
        verify(fixture.candidates).searchWithSemanticQuery(request.capture(), semanticQuery.capture());
        assertThat(request.getValue().keyword()).isBlank();
        assertThat(request.getValue().categoryCode()).isEqualTo("BOTTOM");
        assertThat(request.getValue().color()).isBlank();
        assertThat(semanticQuery.getValue()).contains("黑色上衣", requestWithAnchorAppearance);

        var resolved = FashionQueryIntentResolver.resolve(request.getValue(), FashionSearchScope.EXTERNAL_CANDIDATE);
        assertThat(resolved.criteria().color()).isBlank();
        assertThat(resolved.criteria().sleeveCode()).isBlank();
        assertThat(resolved.criteria().categoryCodes()).contains("BOTTOM");
    }

    @Test
    void explicitColorExclusionOverridesTheVisualAnchorDefaultColor() {
        Fixture fixture = fixture("user-a", "TOP", "BLACK", "0.96");
        when(fixture.candidates.searchWithSemanticQuery(any(), anyString())).thenReturn(result());

        fixture.tools.searchTemporaryGarmentCandidates(
                fixture.referenceId, "SIMILAR", null, null, null,
                List.of("黑色"), null, null, 4);

        ArgumentCaptor<FashionProductSearch> request = ArgumentCaptor.forClass(FashionProductSearch.class);
        verify(fixture.candidates).searchWithSemanticQuery(request.capture(), anyString());
        assertThat(request.getValue().color()).isBlank();
        assertThat(request.getValue().exclusions().colors()).contains("BLACK");
    }

    @Test
    void rejectsForeignOrExpiredReferenceBeforeCallingDatasetSearch() {
        Fixture fixture = fixture("user-a", "TOP", "BLACK", "0.93");
        AgentSessionContext.set("user-b", "session-b", "");

        String response = fixture.tools.searchTemporaryGarmentCandidates(
                fixture.referenceId, "SIMILAR", null, null, null,
                null, null, null, 4);

        assertThat(response).contains("已失效", "不属于当前会话");
        verify(fixture.candidates, never()).searchWithSemanticQuery(any(), anyString());
        assertThat(fixture.artifacts.finish()).isEmpty();
    }

    @Test
    void rejectsUnresolvedReferenceBeforeCallingDatasetSearch() {
        Fixture fixture = fixture("user-a", "TOP", "BLACK", "0.93");

        String response = fixture.tools.searchTemporaryGarmentCandidates(
                "not-a-completed-analysis-reference", "COMPANION", "BOTTOM", null,
                "给刚才的图片找条裤子", null, null, null, 4);

        assertThat(response).contains("已失效", "版本不匹配");
        verify(fixture.candidates, never()).searchWithSemanticQuery(any(), anyString());
        assertThat(fixture.artifacts.finish()).isEmpty();
    }

    @Test
    void requiresClarificationInsteadOfHardFilteringOnLowConfidenceAnchorCategory() {
        Fixture fixture = fixture("user-a", "TOP", "BLACK", "0.60");

        String response = fixture.tools.searchTemporaryGarmentCandidates(
                fixture.referenceId, "SIMILAR", null, null, null,
                null, null, null, 4);

        assertThat(response).contains("类别不够明确");
        verify(fixture.candidates, never()).searchWithSemanticQuery(any(), anyString());
    }

    @Test
    void companionSearchRequiresTargetCategoryAndZeroResultsStayHonest() {
        Fixture fixture = fixture("user-a", "TOP", "BLACK", "0.93");
        when(fixture.candidates.searchWithSemanticQuery(any(), anyString())).thenReturn(result());

        String missingCategory = fixture.tools.searchTemporaryGarmentCandidates(
                fixture.referenceId, "COMPANION", null, null, null,
                null, null, null, 4);
        String noResults = fixture.tools.searchTemporaryGarmentCandidates(
                fixture.referenceId, "COMPANION", "BOTTOM", null, "日常裤子",
                null, null, null, 4);

        assertThat(missingCategory).contains("明确想为图片里的单品搭配哪一类");
        assertThat(noResults).contains("暂未找到", "原条件没有放宽");
        assertThat(fixture.artifacts.finish()).isEmpty();
    }

    @Test
    void rejectsAnOldPhotoReferenceWhenTheCurrentTurnContainsANewImage() {
        Fixture fixture = fixture("user-a", "TOP", "BLACK", "0.96");
        AgentSessionContext.setCurrentImageHashes(Set.of("different-current-image-hash"));

        String response = fixture.tools.searchTemporaryGarmentCandidates(
                fixture.referenceId, "COMPANION", "BOTTOM", null,
                "帮我给这个上衣搭配裤子", null, null, null, 4);

        assertThat(response).contains("本轮新上传照片", "不是同一张图");
        verify(fixture.candidates, never()).searchWithSemanticQuery(any(), anyString());
    }

    @Test
    void rejectsABottomAnchorWhenUserWantsPantsForTheShirt() {
        Fixture fixture = fixture("user-a", "BOTTOM", "BLACK", "0.96");
        AgentSessionContext.setOriginalUserRequest("给这个上衣搭配一条裤子");

        String response = fixture.tools.searchTemporaryGarmentCandidates(
                fixture.referenceId, "COMPANION", "BOTTOM", null,
                "给上衣找裤子", null, null, null, 4);

        assertThat(response).contains("同一部位");
        verify(fixture.candidates, never()).searchWithSemanticQuery(any(), anyString());
    }

    private Fixture fixture(String userId, String category, String color, String confidence) {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir.resolve(userId));
        var image = images.saveIncoming(userId, "upload", new byte[]{1, 2, 3}, "image/png");
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        var result = new TemporaryGarmentImageAnalyzer.Result(
                TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
                TemporaryGarmentImageAnalyzer.SCHEMA_VERSION, OpaqueUserKey.from(userId), "turn",
                image.assetId(), image.version(), image.contentHash(), "黑色上衣",
                List.of(new TemporaryGarmentImageAnalyzer.Garment(
                        "garment-1", category, color, "UNKNOWN", "黑色上衣", "上半身",
                        new BigDecimal(confidence))));
        var reference = references.remember(userId, result).getFirst();
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin(userId);
        AgentSessionContext.set(userId, "session", "");
        FashionDatasetCandidateService candidates = mock(FashionDatasetCandidateService.class);
        when(candidates.hasDeliverableImage(any())).thenReturn(true);
        TemporaryGarmentSearchTools tools = new TemporaryGarmentSearchTools(
                references, images, candidates, artifacts, AiTraceLogger.disabled());
        return new Fixture(reference.id(), tools, candidates, artifacts, references);
    }

    private static FashionDatasetSearchResult result(FashionExternalCandidate... candidates) {
        return new FashionDatasetSearchResult(List.of(candidates), "", "", candidates.length,
                candidates.length, 0, candidates.length, 0, 0, false);
    }

    private static FashionExternalCandidate candidate(String name) {
        return new FashionExternalCandidate("DATASET-look-1-1", name, "TOP", "KNITWEAR",
                "", "BLACK", List.of(), List.of(), List.of(), List.of(), "", "", 0,
                "LOOK-1", 1L, 1, 0.92d, "dataset-image-1", 1, "image/png", "", "hash");
    }

    private record Fixture(
            String referenceId,
            TemporaryGarmentSearchTools tools,
            FashionDatasetCandidateService candidates,
            ToolArtifactCollector artifacts,
            TemporaryGarmentReferenceStore references
    ) { }
}
