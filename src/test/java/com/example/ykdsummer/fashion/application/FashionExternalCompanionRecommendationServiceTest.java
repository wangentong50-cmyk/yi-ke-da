package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionExternalScenarioContext;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.persistence.FashionSentArtifactBindingRepository.FashionSentArtifactBinding;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FashionExternalCompanionRecommendationServiceTest {
    @Test void modelSelectedEarlierGarmentOverridesNewerPageAnchorOnlyAfterExactVersionValidation(){
        var candidates=mock(FashionDatasetCandidateService.class);var selections=new FashionExternalSelectionStore();
        var brown=candidate("brown","棕色上衣","TOP","SHIRT","BROWN",List.of(),List.of(),.9,"look",1);
        var white=candidate("white","白色裤子","BOTTOM","CASUAL_PANTS","WHITE",List.of(),List.of(),.9,"look",1);
        for(var c:List.of(brown,white))when(candidates.findByCandidateCode(c.candidateCode())).thenReturn(java.util.Optional.of(c));
        when(candidates.findBySourceLookId(1)).thenReturn(List.of(white));
        selections.selectAnchor("u",new FashionSentArtifactBinding("EXTERNAL_CANDIDATE",white.candidateCode(),"look",1,1,white.imageSha256(),white.imageAssetId(),1,1,Instant.now(),Instant.now().plusSeconds(100)));
        var ref=new com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Reference("EXTERNAL_CANDIDATE",brown.candidateCode(),brown.imageAssetId(),1);
        var plan=new com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Plan(com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Decision.ROUTE,List.of("recommend_external_companion_garments"),"","COMPANION_SEARCH","SEARCH_EXTERNAL_CANDIDATES",Set.of(),List.of(ref),"EXTERNAL_CANDIDATE","BOTTOM",com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Constraints.empty(),List.of(),false,1);
        var service=new FashionExternalCompanionRecommendationService(candidates,selections);
        try(var owner=RecommendationPreferenceContext.open("u","journey","request");
            var retained=com.example.ykdsummer.ai.orchestration.RetainedGarmentContext.open("u","journey","request",List.of(brown,white));
            var session=com.example.ykdsummer.ai.orchestration.AgentSessionContext.open(new com.example.ykdsummer.ai.orchestration.AgentSessionContext.Snapshot("u","session","request","",plan))){
            var result=service.recommend("u","BOTTOM",null,6);
            assertThat(result.anchor()).isEqualTo(brown);assertThat(result.options()).extracting(o->o.candidate().candidateCode()).containsExactly(white.candidateCode());
            assertThat(selections.currentAnchor("u").orElseThrow().candidateCode()).isEqualTo(brown.candidateCode());
            when(candidates.findByCandidateCode("brown")).thenReturn(java.util.Optional.empty());
            org.assertj.core.api.Assertions.assertThatThrownBy(()->service.recommend("u","BOTTOM",null,6)).isInstanceOf(IllegalArgumentException.class);
        }
    }
    @Test void duplicateSameLookRetainsApprovedNearColorAndExpertCannotPromoteItAboveExact() {
        var candidates=mock(FashionDatasetCandidateService.class);var selections=new FashionExternalSelectionStore();
        var anchor=candidate("top","上衣","TOP","SHIRT","WHITE",List.of(),List.of(),.9,"look",1);
        var cyan=candidate("cyan","青裤","BOTTOM","JEANS","CYAN",List.of(),List.of(),.9,"look",1);
        var near=cyan.withColorMatch(new com.example.ykdsummer.fashion.domain.FashionColorMatch("APPROXIMATE","BLUE","CYAN",
            "PALETTE_REFERENCE",20d,"青色，与目标蓝色有差别",com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.VERSION));
        var blue=candidate("blue","蓝裤","BOTTOM","JEANS","BLUE",List.of(),List.of(),.7,"other",2);
        when(candidates.findByCandidateCode("top")).thenReturn(java.util.Optional.of(anchor));
        when(candidates.findBySourceLookId(1)).thenReturn(List.of(cyan));
        when(candidates.searchWithSemanticQuery(any(),anyString())).thenReturn(new FashionDatasetSearchResult(List.of(blue,near),"","",2,2,0,2,0,0,false));
        selections.selectAnchor("u",new FashionSentArtifactBinding("EXTERNAL_CANDIDATE","top","look",1,1,"hash",anchor.imageAssetId(),1,1,Instant.now(),Instant.now().plusSeconds(100)));
        var experts=spy(new com.example.ykdsummer.ai.service.AgentExpertCoordinator(mock(com.example.ykdsummer.ai.service.LlmToolRoutePlanner.class),new com.fasterxml.jackson.databind.ObjectMapper()));
        org.mockito.Mockito.doReturn(new com.example.ykdsummer.ai.orchestration.AgentExpertContract.Result(List.of("cyan","blue"),"PASS","hash","run",
            com.example.ykdsummer.ai.orchestration.AgentExpertContract.Mode.LLM_CHILDREN,List.of(),List.of(),1,0)).when(experts).evaluate(any());
        var service=new FashionExternalCompanionRecommendationService(candidates,selections);service.setExperts(experts);
        var hard=new com.example.ykdsummer.fashion.domain.FashionCompanionFilters("BLUE","","","","",java.util.Map.of(),java.util.Map.of());
        com.example.ykdsummer.ai.orchestration.AgentExpertContext.set(new com.example.ykdsummer.ai.orchestration.AgentExpertContract.Intent("COMPANION_SEARCH","EXTERNAL_CANDIDATE","BOTTOM",new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode(),Set.of()));
        try(var scope=RecommendationPreferenceContext.open("u","journey","color-test")) {
            var options=service.recommend("u","BOTTOM",null,2,Set.of(),hard).options();
            assertThat(options).extracting(o->o.candidate().candidateCode()).containsExactly("blue","cyan");
            assertThat(options.get(1).candidate().colorMatch()).isEqualTo(near.colorMatch());
            assertThat(options.get(1).sameLookEvidence()).isTrue();verify(experts).evaluate(any());
        } finally {com.example.ykdsummer.ai.orchestration.AgentExpertContext.clear();}
    }
    @Test void sameLookAndVectorBothObeyExplicitColorFilter() {
        var candidates=mock(FashionDatasetCandidateService.class);var selections=new FashionExternalSelectionStore();
        var anchor=candidate("top-1","上衣","TOP","SHIRT","WHITE",List.of(),List.of(),.9,"look",1);
        var black=candidate("black-2","裤子","BOTTOM","JEANS","BLACK",List.of(),List.of(),.99,"look",1);
        var blue=candidate("blue-2","裤子","BOTTOM","JEANS","BLUE",List.of(),List.of(),.7,"look2",2);
        when(candidates.findByCandidateCode(anchor.candidateCode())).thenReturn(java.util.Optional.of(anchor));
        when(candidates.findBySourceLookId(1)).thenReturn(List.of(black));
        when(candidates.searchWithSemanticQuery(any(FashionProductSearch.class),anyString())).thenReturn(new FashionDatasetSearchResult(List.of(black,blue),"","",2,2,0,2,0,0,false));
        selections.selectAnchor("u",new FashionSentArtifactBinding("EXTERNAL_CANDIDATE",anchor.candidateCode(),"look",1,1,"hash",anchor.imageAssetId(),1,1,Instant.now(),Instant.now().plusSeconds(100)));
        var service=new FashionExternalCompanionRecommendationService(candidates,selections);
        var hard=new com.example.ykdsummer.fashion.domain.FashionCompanionFilters("BLUE","","","","",java.util.Map.of(),java.util.Map.of());
        assertThat(service.recommend("u","BOTTOM",null,6,java.util.Set.of(),hard).options()).extracting(o->o.candidate().candidateCode()).containsExactly("blue-2");
    }

    @Test
    void retrievesOnlyTheOppositeCategoryAndKeepsTheQuotedAnchor() {
        FashionDatasetCandidateService candidates = mock(FashionDatasetCandidateService.class);
        FashionExternalSelectionStore selections = new FashionExternalSelectionStore();
        FashionExternalCandidate anchor = candidate("DATASET-look-1-1", "牛仔马甲", "OUTERWEAR", "VEST",
                "BLUE", List.of("CASUAL"), List.of("SPRING_AUTUMN"), 1, "look-1", 1L);
        FashionExternalCandidate sameLookBottom = candidate("DATASET-look-1-2", "米色休闲裤", "BOTTOM", "CASUAL_PANTS",
                "BEIGE", List.of("CASUAL"), List.of("SUMMER"), -1, "look-1", 2L);
        FashionExternalCandidate wrongTop = candidate("DATASET-look-2-1", "白色短袖", "TOP", "T_SHIRT",
                "WHITE", List.of("CASUAL"), List.of("SUMMER"), .95, "look-2", 2L);
        when(candidates.findByCandidateCode(anchor.candidateCode())).thenReturn(java.util.Optional.of(anchor));
        when(candidates.findBySourceLookId(anyLong())).thenReturn(List.of(sameLookBottom));
        when(candidates.searchWithSemanticQuery(any(FashionProductSearch.class), anyString()))
                .thenReturn(new FashionDatasetSearchResult(List.of(sameLookBottom), "", "BOTTOM", 3, 1,
                        0, 1, 0, 0, false));

        selections.selectAnchor("user-1", new FashionSentArtifactBinding(
                "EXTERNAL_CANDIDATE", anchor.candidateCode(), "look-1", 1L, 1, "a".repeat(64),
                "asset-1", 1, 1, Instant.now(), Instant.now().plusSeconds(1800)));
        FashionExternalCompanionRecommendationService service =
                new FashionExternalCompanionRecommendationService(candidates, selections);

        var result = service.recommend("user-1", "下装",
                new FashionExternalScenarioContext("杭州", "明天", "杭州，31°C，多云，湿度68%",
                        List.of("出游"), List.of("夏季"), List.of(), null), 3);

        assertThat(result.anchor().candidateCode()).isEqualTo(anchor.candidateCode());
        assertThat(result.targetCategoryCode()).isEqualTo("BOTTOM");
        assertThat(result.options()).hasSize(1);
        assertThat(result.options().getFirst().candidate().candidateCode()).isEqualTo(sameLookBottom.candidateCode());
        assertThat(result.options().getFirst().sameLookEvidence()).isTrue();
        assertThat(result.semanticQuery()).contains("牛仔马甲", "杭州", "31°C", "下装");
        assertThat(result.options()).allMatch(option -> option.candidate().categoryCode().equals("BOTTOM"));
    }

    @Test
    void refusesToSearchWithoutAResolvedExternalAnchor() {
        FashionDatasetCandidateService candidates = mock(FashionDatasetCandidateService.class);
        FashionExternalCompanionRecommendationService service =
                new FashionExternalCompanionRecommendationService(candidates, new FashionExternalSelectionStore());

        var result = service.recommend("user-without-anchor", "BOTTOM",
                new FashionExternalScenarioContext(null, null, null, List.of(), List.of(), List.of(), null), 3);

        assertThat(result.anchor()).isNull();
        assertThat(result.options()).isEmpty();
    }

    @Test void sameLookSupplementCannotBypassCategoryScopedColorDislike() {
        var candidates=mock(FashionDatasetCandidateService.class);
        var selections=mock(FashionExternalSelectionStore.class);
        var preferences=mock(FashionRecommendationPreferences.class);
        var anchor=candidate("top-1","上衣","TOP","SHIRT","WHITE",List.of(),List.of(),.9,"look",1);
        var black=candidate("pants-2","黑色裤子","BOTTOM","JEANS","BLACK",List.of(),List.of(),.9,"look",1);
        var blue=candidate("blue-2","蓝色裤子","BOTTOM","JEANS","BLUE",List.of(),List.of(),.8,"look2",2);
        var blackCasual=candidate("casual-2","黑色休闲裤","BOTTOM","CASUAL_PANTS","BLACK",List.of(),List.of(),.7,"look3",3);
        when(selections.currentAnchor("u")).thenReturn(java.util.Optional.of(new com.example.ykdsummer.fashion.persistence.FashionExternalSelectionRepository.Anchor(
            anchor.candidateCode(),"look",1,1,"",anchor.imageAssetId(),1,java.time.Instant.now(),java.time.Instant.now().plusSeconds(100))));
        when(candidates.findByCandidateCode(anchor.candidateCode())).thenReturn(java.util.Optional.of(anchor));
        when(candidates.findBySourceLookId(1)).thenReturn(List.of(black,blue,blackCasual));
        var p=new com.example.ykdsummer.fashion.domain.FashionUserPreference(1,"COLOR","BLACK","NEGATIVE",java.math.BigDecimal.ONE,
            java.math.BigDecimal.ONE,"MEMBER_CONFIRMED","",null,null,"CATEGORY","JEANS",0);
        when(preferences.forUser("u")).thenReturn(List.of(p));
        var service=new FashionExternalCompanionRecommendationService(candidates,selections);service.setPreferenceInputs(preferences);
        var result=service.recommend("u","BOTTOM",null,6);
        assertThat(result.options()).extracting(o->o.candidate().candidateCode()).contains(blue.candidateCode(),blackCasual.candidateCode()).doesNotContain(black.candidateCode());
    }

    @Test void expertsReceiveOnlyFinalCompanionsAndActualAnchorWithoutNestedReview(){
        var candidates=mock(FashionDatasetCandidateService.class);var selections=mock(FashionExternalSelectionStore.class);
        var anchor=candidate("top","上衣","TOP","SHIRT","WHITE",List.of("CASUAL"),List.of(),.9,"look",1);
        var pants=candidate("pants","蓝色裤子","BOTTOM","JEANS","BLUE",List.of("CASUAL"),List.of(),.8,"look",1);
        var rejected=candidate("old","已经展示","BOTTOM","JEANS","BLUE",List.of(),List.of(),.8,"look",1);
        var intent=new com.example.ykdsummer.ai.orchestration.AgentExpertContract.Intent("COMPANION_SEARCH","EXTERNAL_CANDIDATE","BOTTOM",new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode(),Set.of());
        when(selections.currentAnchor("u")).thenReturn(java.util.Optional.of(new com.example.ykdsummer.fashion.persistence.FashionExternalSelectionRepository.Anchor(
            "top","look",1,1,"",anchor.imageAssetId(),1,Instant.now(),Instant.now().plusSeconds(100))));
        when(candidates.findByCandidateCode("top")).thenReturn(java.util.Optional.of(anchor));when(candidates.findBySourceLookId(1)).thenReturn(List.of(pants,rejected));
        when(candidates.searchWithSemanticQuery(any(),anyString())).thenAnswer(a->{
            assertThat(com.example.ykdsummer.ai.orchestration.AgentExpertContext.current()).isNull();
            return new FashionDatasetSearchResult(List.of(pants,rejected),"","",2,2,0,2,0,0,false);
        });
        var experts=spy(new com.example.ykdsummer.ai.service.AgentExpertCoordinator(mock(com.example.ykdsummer.ai.service.LlmToolRoutePlanner.class),new com.fasterxml.jackson.databind.ObjectMapper()));
        var service=new FashionExternalCompanionRecommendationService(candidates,selections);service.setExperts(experts);
        com.example.ykdsummer.ai.orchestration.AgentExpertContext.set(intent);
        try(var scope=RecommendationPreferenceContext.open("u","journey","r1")){
            assertThat(service.recommend("u","BOTTOM",null,6,Set.of("old")).options()).extracting(o->o.candidate().candidateCode()).containsExactly("pants");
            var captured=org.mockito.ArgumentCaptor.forClass(com.example.ykdsummer.ai.orchestration.AgentExpertContract.Request.class);
            verify(experts,times(1)).evaluate(captured.capture());var request=captured.getValue();
            assertThat(request.retained().candidateId()).isEqualTo("top");assertThat(request.candidates()).hasSize(1);
            assertThat(request.excludedIds()).contains("old");assertThat(request.intent().targetSlot()).isEqualTo("BOTTOM");
            assertThat(com.example.ykdsummer.ai.orchestration.AgentExpertContext.current()).isSameAs(intent);
        }finally{com.example.ykdsummer.ai.orchestration.AgentExpertContext.clear();}
    }

    private static FashionExternalCandidate candidate(String code, String name, String category, String subCategory,
            String color, List<String> styles, List<String> seasons, double score, String look, long lookId) {
        return new FashionExternalCandidate(code, name, category, subCategory, "UNISEX", color, List.of(), styles,
                seasons, List.of("TRAVEL"), "RELAXED", "SOLID", 1, look, lookId, code.endsWith("-2") ? 2 : 1,
                score, "asset-" + code, 1, "image/png", "", "b".repeat(64));
    }
}
