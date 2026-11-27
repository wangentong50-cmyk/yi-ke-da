package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.weather.StoreWeatherPolicy;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StorefrontSearchStateCompilerTest {
    @Test void outfitCountKeepsItsTaskScopeAndCanBeExplicitlyCleared()throws Exception{
        var original=json.readValue("{\"category\":\"TOP\",\"outfitCount\":3}",StorefrontVisualGuideService.Query.class);
        var continuation=json.readTree("{\"action\":\"PHOTO_CONTINUE\",\"queryUpdateMode\":\"REFINE\",\"colors\":[]}");
        assertThat(StorefrontSearchStateCompiler.compile(original,plain("TOP"),continuation).query().outfitCount()).isEqualTo(3);
        assertThat(StorefrontSearchStateCompiler.compile(original,plain("BOTTOM"),continuation).query().outfitCount()).isZero();
        ((ObjectNode)continuation).set("proposalQueryPatch",json.readTree("{\"outfitCount\":0}"));
        assertThat(StorefrontSearchStateCompiler.compile(original,plain("TOP"),continuation).query().outfitCount()).isZero();
        assertThat(original.withoutPositiveColor().outfitCount()).isEqualTo(3);
        assertThat(original.changed("COLOR","WHITE").outfitCount()).isEqualTo(3);
        assertThatThrownBy(()->json.readValue("{\"category\":\"TOP\",\"outfitCount\":7}",StorefrontVisualGuideService.Query.class)).hasMessageContaining("0至6");
    }
    @Test void aVerifiedPositiveColorClearIsAnExplicitPatchInsteadOfAnEmptyDefault(){
        var next=plain("PANTS");var n=proposalUnchecked(next);
        when(reviewer.verify(anyString(),any(),any())).thenReturn(new FashionSearchPlanVerifier.Verification("REFINE",Set.of("colors"),Set.of("colors")));
        var old=new StorefrontVisualGuideService.State("old",plain("PANTS"),null,false,List.of(),List.of(),Set.of(),List.of());
        ReflectionTestUtils.invokeMethod(guide(),"verifiedQuery",n,old,"颜色不限，还是要长裤",next);
        assertThat(StorefrontSearchStateCompiler.clearsPositiveColors(n)).isTrue();assertThat(n.path("proposalQueryPatch").path("color").asText()).isEmpty();
    }
    private ObjectNode proposalUnchecked(StorefrontVisualGuideService.Query q){try{return proposal("SEARCH",q);}catch(Exception e){throw new RuntimeException(e);}}
    final ObjectMapper json=new ObjectMapper();
    StorefrontVisualGuideService.Query query(String category)throws Exception {
        return json.readValue("{\"category\":\""+category+"\",\"occasion\":\"COMMUTE\",\"shape\":{\"LENGTH\":\"FULL_LENGTH\"},\"excluded\":{\"COLOR\":[\"BLACK\"]}}",StorefrontVisualGuideService.Query.class);
    }
    StorefrontVisualGuideService.Query plain(String category){return new StorefrontVisualGuideService.Query(category,"","","","","","",false,false,"");}
    ObjectNode proposal(String action,StorefrontVisualGuideService.Query q)throws Exception {
        var n=json.createObjectNode();n.put("action",action);n.set("query",json.valueToTree(q));n.putArray("colors");n.putObject("proposalQueryPatch");return n;
    }
    @ParameterizedTest @CsvSource({"PANTS,TOP","TOP,PANTS","BOTTOM,OUTERWEAR","OUTERWEAR,BOTTOM","JEANS,T_SHIRT","T_SHIRT,JEANS"})
    void switchingBodySlotResetsOnlyTargetSpecificConditions(String before,String after)throws Exception {
        var prior=query(before);var next=plain(after);var result=StorefrontSearchStateCompiler.compile(prior,next,proposal("COMPANION_SEARCH",next));
        assertThat(result.newTarget()).isTrue();assertThat(result.query().category()).isEqualTo(next.category());
        assertThat(result.query().shape()).isEmpty();assertThat(result.query().excluded()).isEmpty();assertThat(result.query().occasion()).isEqualTo("COMMUTE");
    }
    @Test void sameTargetEmptyDefaultsMeanKeepAndExplicitPatchMeansClear()throws Exception {
        var prior=query("PANTS");var next=plain("PANTS");var intent=proposal("SEARCH",next);
        var preserved=StorefrontSearchStateCompiler.compile(prior,next,intent);
        assertThat(preserved.query().shape()).containsEntry("LENGTH","FULL_LENGTH");assertThat(preserved.query().excluded()).containsKey("COLOR");
        ((ObjectNode)intent.path("proposalQueryPatch")).putObject("shape").put("LENGTH","");
        var cleared=StorefrontSearchStateCompiler.compile(prior,next,intent);
        assertThat(cleared.query().shape()).isEmpty();assertThat(cleared.query().excluded()).containsKey("COLOR");
    }
    @Test void explicitFreshTargetDoesNotInheritOldRestrictionsInSameBodySlot()throws Exception {
        var n=proposal("SEARCH",plain("PANTS"));n.put("queryUpdateMode","NEW_TARGET");
        var result=StorefrontSearchStateCompiler.compile(query("PANTS"),plain("PANTS"),n);
        assertThat(result.newTarget()).isTrue();assertThat(result.query().shape()).isEmpty();assertThat(result.query().excluded()).isEmpty();
    }
    @Test void continueNeverSilentlyChangesBodySlot()throws Exception {
        var n=proposal("NEXT_BATCH",plain("TOP"));
        assertThatThrownBy(()->StorefrontSearchStateCompiler.compile(query("PANTS"),plain("TOP"),n)).hasMessageContaining("continuation");
        var prior=query("PANTS");assertThat(StorefrontSearchStateCompiler.compile(prior,plain("PANTS"),proposal("NEXT_BATCH",plain("PANTS"))).query()).isEqualTo(prior);
    }
    @Test void unknownPatchCannotCreateNewExecutableFields()throws Exception {
        var n=proposal("SEARCH",plain("TOP"));((ObjectNode)n.path("proposalQueryPatch")).put("madeUp",true);
        assertThatThrownBy(()->StorefrontSearchStateCompiler.compile(null,plain("TOP"),n)).hasMessageContaining("Unknown query field");
    }
    @Test void buttonAndPhotoPatchUseTheSameCrossSlotRules()throws Exception {
        var changed=StorefrontSearchStateCompiler.applyExplicitPatch(query("PANTS"),json.readTree("{\"category\":\"TOP\",\"preferred\":{\"STYLE\":\"CASUAL\"}}"));
        assertThat(changed.category()).isEqualTo("TOP");assertThat(changed.shape()).isEmpty();assertThat(changed.excluded()).isEmpty();assertThat(changed.preferred()).containsEntry("STYLE","CASUAL");
    }
    final FashionSearchPlanVerifier reviewer=mock(FashionSearchPlanVerifier.class);
    final FashionExternalSelectionStore selections=mock(FashionExternalSelectionStore.class);
    final FashionDatasetCandidateService candidates=mock(FashionDatasetCandidateService.class);
    StorefrontVisualGuideService guide(){
        var guide=new StorefrontVisualGuideService(mock(JdbcTemplate.class),json,mock(LlmToolRoutePlanner.class),mock(StorefrontTurnStore.class),candidates,selections,mock(FashionRecommendationPreferences.class),mock(VisualMemoryPolicyStore.class),mock(StoreWeatherPolicy.class),mock(StorefrontCandidateFeedbackService.class),mock(FashionSearchContextStore.class));
        ReflectionTestUtils.setField(guide,"searchVerifier",reviewer);return guide;
    }
    @ParameterizedTest @CsvSource({"REFINE","CONTINUE","NEW_TARGET"})
    void secondaryFieldMaskCannotUndoThePrimaryTarget(String mode)throws Exception {
        var n=proposal("COMPANION_SEARCH",plain("TOP"));n.put("anchorCandidateId","selected-pants");
        var old=new StorefrontVisualGuideService.State("old",query("PANTS"),null,false,List.of(),List.of(),Set.of(),List.of());
        when(reviewer.verify(anyString(),any(),any())).thenReturn(new FashionSearchPlanVerifier.Verification(mode,Set.of(),Set.of()));
        var next=(StorefrontVisualGuideService.Query)ReflectionTestUtils.invokeMethod(guide(),"verifiedQuery",n,old,"保留裤子，找上衣",plain("TOP"));
        assertThat(next.category()).isEqualTo("TOP");assertThat(next.shape()).isEmpty();assertThat(next.excluded()).isEmpty();assertThat(next.occasion()).isEqualTo("COMMUTE");
        verify(reviewer).verify(anyString(),argThat((Object value)->((JsonNode)value).path("query").path("category").asText().equals("TOP")&&((JsonNode)value).path("executionState").path("compiled").asBoolean()),any());
    }
    FashionExternalCandidate pants(){return new FashionExternalCandidate("pants-1","橄榄绿休闲裤","BOTTOM","CASUAL_PANTS","","OLIVE",List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"LOOK",1,1,1,"catalog-asset",1,"image/png","","source-hash");}
    void selected(){var c=pants();when(candidates.findByCandidateCode(c.candidateCode())).thenReturn(Optional.of(c));when(selections.currentAnchor("user")).thenReturn(Optional.of(new com.example.ykdsummer.fashion.persistence.FashionExternalSelectionRepository.Anchor(c.candidateCode(),"LOOK",1,1,c.imageSha256(),c.imageAssetId(),1,java.time.Instant.now(),java.time.Instant.now().plusSeconds(60))));}
    ObjectNode simple()throws Exception {var n=proposal("COMPANION_SEARCH",plain("TOP"));n.put("searchScope","COMPANION");n.put("anchorIntent","EXPLICIT");n.put("anchorEvidence","保留刚选的这条裤子");n.put("anchorCandidateId","pants-1");n.put("confidence",.95);return n;}
    @Test void simpleOwnedSelectedCompanionSkipsTheSecondModelButComplexRequestDoesNot()throws Exception {
        selected();var guide=guide();var n=simple();
        try(var scope=RecommendationPreferenceContext.open("user","journey","request")) {
            assertThat(guide.simpleCompanion(n,"保留刚选的这条裤子，帮我找上衣",plain("TOP"))).isTrue();
            assertThat(guide.simpleCompanion(n,"保留刚选的这条裤子，帮我找上衣，不要黑色",plain("TOP"))).isFalse();
            ReflectionTestUtils.invokeMethod(guide,"verifiedQuery",n,null,"保留刚选的这条裤子，帮我找上衣",plain("TOP"));
        }
        verifyNoInteractions(reviewer);
    }
    @Test void staleOrForeignSelectedSourceCannotTakeTheFastPath()throws Exception {
        selected();var guide=guide();var n=simple();n.put("anchorCandidateId","foreign-pants");
        try(var scope=RecommendationPreferenceContext.open("user","journey","request")) {assertThat(guide.simpleCompanion(n,"保留刚选的这条裤子，帮我找上衣",plain("TOP"))).isFalse();}
    }
    @Test void copiedCatalogAnchorMustMatchOriginalAssetVersionAndHash(){
        var c=pants();var origin=new FashionSelectedOutfitStore.GarmentOrigin("ref","session","public",c.imageAssetId(),1,c.imageSha256(),"rendered-hash");
        var g=new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,c.candidateCode(),c.displayName(),"BOTTOM","BOTTOM","OLIVE","user","private-copy",1,origin);
        assertThat(StorefrontVisualGuideService.retainedSourceMatches(c,g)).isTrue();
        var stale=new FashionSelectedOutfitStore.GarmentOrigin("ref","session","public",c.imageAssetId(),2,c.imageSha256(),"rendered-hash");
        assertThat(StorefrontVisualGuideService.retainedSourceMatches(c,new FashionSelectedOutfitStore.Garment(g.scope(),0,g.candidateCode(),g.displayName(),g.role(),g.categoryCode(),g.colorPrimary(),g.assetOwner(),g.assetId(),1,stale))).isFalse();
    }
    @Test void explicitSemanticRejectionStillPreventsExecution()throws Exception {
        when(reviewer.verify(anyString(),any(),any())).thenThrow(new IllegalArgumentException("否定被反转"));
        var n=proposal("SEARCH",plain("TOP"));assertThatThrownBy(()->ReflectionTestUtils.invokeMethod(guide(),"verifiedQuery",n,null,"不要黑色上衣",plain("TOP"))).hasMessageContaining("否定被反转");
    }
    @Test void sharedLayeringRequirementsAreCompiledBeforeReviewAndCanBeExplicitlyCleared()throws Exception {
        var prior=json.readValue("{\"category\":\"PANTS\",\"occasion\":\"COMMUTE\",\"layering\":true,\"offSeason\":true}",StorefrontVisualGuideService.Query.class);
        var n=proposal("COMPANION_SEARCH",plain("TOP"));var next=StorefrontSearchStateCompiler.compile(prior,plain("TOP"),n).query();
        assertThat(next.layering()).isTrue();assertThat(next.offSeason()).isTrue();
        ((ObjectNode)n.path("proposalQueryPatch")).put("layering",false);n.put("clearOccasion",true);
        next=StorefrontSearchStateCompiler.compile(prior,plain("TOP"),n).query();assertThat(next.layering()).isFalse();assertThat(next.occasion()).isEmpty();
    }
    @Test void explicitPatchCannotSwitchAwayFromPrimaryTarget()throws Exception {
        var n=proposal("SEARCH",plain("TOP"));((ObjectNode)n.path("proposalQueryPatch")).put("category","PANTS");
        assertThatThrownBy(()->StorefrontSearchStateCompiler.compile(null,plain("TOP"),n)).hasMessageContaining("primary proposal target");
    }
    @Test void patchCannotBypassTypedColorEvidenceEvenWhenReviewerWouldApprove()throws Exception {
        var n=proposal("SEARCH",plain("TOP"));((ObjectNode)n.path("proposalQueryPatch")).put("color","BLACK");
        assertThatThrownBy(()->ReflectionTestUtils.invokeMethod(guide(),"verifiedQuery",n,null,"找上衣",plain("TOP"))).hasMessageContaining("本轮颜色合同");
        verifyNoInteractions(reviewer);
    }
    @Test void mainSearchSheetCannotInheritPantsLengthAfterSwitchingToTop()throws Exception {
        var jdbc=mock(JdbcTemplate.class);var contexts=mock(FashionSearchContextStore.class);
        var old=json.createObjectNode();old.set("query",json.valueToTree(query("PANTS")));
        when(jdbc.query(anyString(),any(org.springframework.jdbc.core.RowMapper.class),eq("journey"),eq("storefront:test"))).thenReturn(List.of(json.writeValueAsString(old)));
        var plan=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of(),"","find top","SEARCH",Set.of(),List.of(),"EXTERNAL_CANDIDATE","TOP",new LlmToolRoutePlanner.Constraints("TOP",Set.of(),Set.of()),List.of(),false,.95);
        try(var owner=RecommendationPreferenceContext.open("storefront:test","journey","request");var visual=VisualRecommendationContext.open(null)) {
            new StorefrontSearchSheetStore(jdbc,json,contexts).prepare(plan,new FashionSearchPlanVerifier.Verification("REFINE",Set.of(),Set.of()),"保留裤子，找上衣");
            assertThat(VisualRecommendationContext.facts().query()).containsEntry("category","TOP").containsEntry("occasion","COMMUTE");
            assertThat((Map<?,?>)VisualRecommendationContext.facts().query().get("shape")).isEmpty();
            assertThat((Map<?,?>)VisualRecommendationContext.facts().query().get("excluded")).isEmpty();
        }
    }

    @Test void aModelCannotSkipReviewByResettingAnUnchangedTarget()throws Exception {
        selected();var n=simple();n.put("queryUpdateMode","NEW_TARGET");
        var old=new StorefrontVisualGuideService.State("old",plain("TOP"),null,false,List.of(),List.of(),Set.of(),List.of());
        try(var owner=RecommendationPreferenceContext.open("user","journey","request")) {
            ReflectionTestUtils.invokeMethod(guide(),"verifiedQuery",n,old,"保留刚选的这条裤子，帮我找上衣",plain("TOP"));
        }
        verify(reviewer).verify(anyString(),any(),any());
    }

    @Test void aShortColorWordMustNotMasqueradeAsAnOwnedGarmentInTheFastPath()throws Exception {
        selected();var n=simple();n.put("anchorEvidence","橄榄绿");
        try(var owner=RecommendationPreferenceContext.open("user","journey","request")) {
            assertThat(guide().simpleCompanion(n,"帮我找橄榄绿上衣",plain("TOP"))).isFalse();
        }
    }
    @Test void reviewedPointerToSelectedPantsDoesNotNeedARepeatedAnchorMenu()throws Exception {
        selected();var n=simple();n.put("anchorEvidence","这个橄榄绿的裤子");
        try(var owner=RecommendationPreferenceContext.open("user","journey","request")) {
            var service=guide();
            assertThat((Boolean)ReflectionTestUtils.invokeMethod(service,"explicitSelectedAnchor","user",n,"用这个橄榄绿的裤子给我搭配上衣","TOP")).isTrue();
            assertThat(service.simpleCompanion(n,"用这个橄榄绿的裤子给我搭配上衣",plain("TOP"))).isFalse();
        }
    }

    @Test void anOwnedCatalogPantsIdCannotStandInForTheCustomersUpperGarment()throws Exception {
        selected();var n=proposal("COMPANION_SEARCH",plain("BOTTOM"));n.put("anchorCandidateId","pants-1");n.put("anchorEvidence","搭配我自己的上衣");
        try(var owner=RecommendationPreferenceContext.open("user","journey","request")) {
            assertThatThrownBy(()->ReflectionTestUtils.invokeMethod(guide(),"verifiedQuery",n,null,"搭配我自己的上衣找裤子",plain("BOTTOM"))).hasMessageContaining("本人照片衣物");
        }
        verifyNoInteractions(reviewer);
    }

    @Test void aClarificationMenuWithAnExecutableQueryMustStillPassSemanticReview()throws Exception {
        var n=proposal("CLARIFY",plain("BOTTOM"));
        when(reviewer.verify(anyString(),any(),any())).thenThrow(new IllegalArgumentException("条件尚未核验"));
        assertThatThrownBy(()->ReflectionTestUtils.invokeMethod(guide(),"verifiedQuery",n,null,"找裤子",plain("BOTTOM"))).hasMessageContaining("条件尚未核验");
        verify(reviewer).verify(anyString(),any(),any());
    }

}
