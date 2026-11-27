package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class StorefrontCandidateFeedbackServiceTest {
    @Test void explicitRestoreUsesOldSelectedBatchWhileDirectOldFeedbackAgainstNewBatchIsRejected() {
        var old=SelectionAction.catalogCandidate("old","A",1);
        var latest=SelectionAction.catalogCandidate("latest","B",1);
        when(turns.timeline("journey")).thenReturn(List.of(
            json.valueToTree(Map.of("attachments",List.of(Map.of("selectionAction",old)))),
            json.valueToTree(Map.of("attachments",List.of(Map.of("selectionAction",latest))))));
        selections.openRecommendation("user","old","",List.of(new FashionExternalSelectionStore.RecommendationOption(1,"A")));selections.selectOption("user",1);
        assertThat(service.selectedFeedbackAction("journey","user")).contains(old);
        selections.openRecommendation("user","latest","",List.of(new FashionExternalSelectionStore.RecommendationOption(1,"B")));selections.selectOption("user",1);
        assertThat(service.selectedFeedbackAction("journey","user")).contains(latest);
        assertThatThrownBy(()->service.validatedCandidate("journey","user",old)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("候选已经换过");
    }
    @Test void blueIntentSurvivesNearReplacementAndRetainedNearFacts()throws Exception {
        var actions=List.of(SelectionAction.catalogCandidate("batch","A",1),SelectionAction.catalogCandidate("batch","B",2));
        var near=candidate("C","CYAN").withColorMatch(new FashionColorMatch("APPROXIMATE","BLUE","CYAN","PALETTE_REFERENCE",20d,"近似色",FashionColorTaxonomy.VERSION));
        var retained=candidate("B","CYAN").withColorMatch(near.colorMatch());
        when(turns.timeline("journey")).thenReturn(List.of(json.valueToTree(Map.of("attachments",List.of(
            Map.of("selectionAction",actions.getFirst()),Map.of("selectionAction",actions.getLast(),"candidateSnapshot",FashionCandidateSnapshot.of(retained,"query")))))));
        for(var c:List.of(candidate("A","BLACK"),candidate("B","CYAN"),candidate("C","CYAN"))){when(candidates.findByCandidateCode(c.candidateCode())).thenReturn(Optional.of(c));}
        when(candidates.image(any())).thenReturn(Optional.of(new byte[]{1}));when(preferences.forUser("user")).thenReturn(List.of());
        when(candidates.searchWithSemanticQuery(any(),anyString(),anyList())).thenAnswer(a->{assertThat(((FashionProductSearch)a.getArgument(0)).color()).isEqualTo("BLUE");return new FashionDatasetSearchResult(List.of(near),"","",1,1,0,1,0,0,false);});
        when(store.find("journey","feedback","user")).thenReturn(new StorefrontCandidateFeedbackStore.Row("feedback","","","[]","[]",null,"ACTIVE",false));
        var facts=new VisualRecommendationContext.Facts(Map.of("category","TOP","color","BLUE"),null,false);
        try(var scope=VisualRecommendationContext.open(new VisualRecommendationContext.State(Set.of(),g->true,"DAILY",facts))){
            var result=service.execute("journey","user","feedback",new StorefrontCandidateFeedbackService.Request("DISLIKE",actions.getFirst(),List.of("NOT_MATCHING"),null));
            assertThat(result.attachments()).hasSize(2).allSatisfy(a->assertThat(a.candidateSnapshot().colorMatch().mode()).isEqualTo("APPROXIMATE"));
            assertThat(selections.currentRecommendation("user").orElseThrow().options()).allSatisfy(o->assertThat(o.colorMatch().targetColor()).isEqualTo("BLUE"));
        }
    }
    @Test void wholeOutfitMismatchOnlyReplacesComplementInSessionEvenForMember()throws Exception {
        var old=List.of(SelectionAction.catalogCandidate("batch","A",1),SelectionAction.catalogCandidate("batch","B",2));
        when(turns.timeline("journey")).thenReturn(List.of(json.valueToTree(Map.of("attachments",old.stream().map(a->Map.of("selectionAction",a)).toList()))));
        for(var c:List.of(candidate("A","BLACK"),candidate("B","BLUE"),candidate("C","GRAY"))){when(candidates.findByCandidateCode(c.candidateCode())).thenReturn(Optional.of(c));when(candidates.image(c)).thenReturn(Optional.of(new byte[]{1}));}
        when(preferences.forUser("user")).thenReturn(List.of());
        when(candidates.searchWithSemanticQuery(any(),anyString(),anyList())).thenReturn(new FashionDatasetSearchResult(List.of(candidate("C","GRAY")),"","",1,1,0,1,0,0,false));
        when(store.find("journey","feedback","user")).thenReturn(new StorefrontCandidateFeedbackStore.Row("feedback","","","[]","[]",null,"ACTIVE",false));
        when(jdbc.queryForObject(anyString(),eq(Integer.class),eq("journey"),eq("user"))).thenReturn(1);
        var result=service.execute("journey","user","feedback",new StorefrontCandidateFeedbackService.Request("DISLIKE",old.getFirst(),List.of("NOT_MATCHING"),null));
        assertThat(result.savedLongTerm()).isFalse();
        verify(store,never()).saved(anyString(),anyString(),anyString());verifyNoInteractions(core);
        assertThat(result.message()).contains("本次体验");
    }
    @Test void replacementKeepsSavedPaletteInsteadOfReplacingBrightTopWithNavy()throws Exception {
        var original=List.of(SelectionAction.catalogCandidate("batch","A",1),SelectionAction.catalogCandidate("batch","B",2));
        when(turns.timeline("journey")).thenReturn(List.of(json.valueToTree(Map.of("attachments",original.stream().map(a->Map.of("selectionAction",a)).toList()))));
        for(var c:List.of(candidate("A","RED"),candidate("B","YELLOW"),candidate("N","NAVY"),candidate("P","PINK"))) {
            when(candidates.findByCandidateCode(c.candidateCode())).thenReturn(Optional.of(c));when(candidates.image(c)).thenReturn(Optional.of(new byte[]{1}));
        }
        when(preferences.forUser("user")).thenReturn(List.of());
        when(candidates.searchWithSemanticQuery(any(),anyString(),anyList())).thenReturn(new FashionDatasetSearchResult(List.of(candidate("N","NAVY"),candidate("P","PINK")),"","",2,2,0,2,0,0,false));
        when(store.find("journey","feedback","user")).thenReturn(new StorefrontCandidateFeedbackStore.Row("feedback","","","[]","[]",null,"ACTIVE",false));
        var facts=new VisualRecommendationContext.Facts(Map.of("category","TOP","palette","LIVELY","color","RED"),null,false);
        try(var scope=VisualRecommendationContext.open(new VisualRecommendationContext.State(Set.of(),g->true,"DAILY",facts))) {
            var result=service.execute("journey","user","feedback",new StorefrontCandidateFeedbackService.Request("DISLIKE",original.getFirst(),List.of("COLOR"),null));
            assertThat(result.attachments()).extracting(a->a.selectionAction().candidateId()).containsExactly("P","B");
        }
    }
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    final StorefrontTurnStore turns=mock(StorefrontTurnStore.class);
    final StorefrontCandidateFeedbackStore store=mock(StorefrontCandidateFeedbackStore.class);
    final FashionDatasetCandidateService candidates=mock(FashionDatasetCandidateService.class);
    final FashionExternalSelectionStore selections=new FashionExternalSelectionStore();
    final FashionRecommendationPreferences preferences=mock(FashionRecommendationPreferences.class);
    final FashionCoreService core=mock(FashionCoreService.class);
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final StorefrontCandidateFeedbackService service=new StorefrontCandidateFeedbackService(store,turns,candidates,selections,
        mock(FashionExternalCompanionRecommendationService.class),mock(TemporaryGarmentReferenceStore.class),mock(LocalImageAssetStore.class),preferences,core,json,jdbc);

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"false,true","true,true","true,false"})
    void replacesOnlyRejectedOptionAndAutomaticallyRemembersOnlyVerifiedMembers(boolean member,boolean colorReason) throws Exception {
        var old=List.of(SelectionAction.catalogCandidate("batch","A",1),SelectionAction.catalogCandidate("batch","B",2),SelectionAction.catalogCandidate("batch","C",3));
        when(turns.timeline("journey")).thenReturn(List.of(json.valueToTree(Map.of("attachments",old.stream().map(a->Map.of("selectionAction",a)).toList()))));
        var a=candidate("A","BLACK");var b=candidate("B","BLUE");var c=candidate("C","GREEN");var anotherBlack=candidate("D","BLACK");var white=candidate("E","WHITE");
        for(var item:List.of(a,b,c,anotherBlack,white)) {when(candidates.findByCandidateCode(item.candidateCode())).thenReturn(Optional.of(item));when(candidates.image(item)).thenReturn(Optional.of(new byte[]{1,2}));}
        when(preferences.forUser("user")).thenReturn(List.of());
        when(candidates.searchWithSemanticQuery(any(),anyString(),anyList())).thenReturn(new FashionDatasetSearchResult(List.of(anotherBlack,white),"","",2,2,0,2,0,0,false));
        when(store.find("journey","feedback","user")).thenReturn(new StorefrontCandidateFeedbackStore.Row("feedback","","","[]","[]",null,"ACTIVE",false));
        when(jdbc.queryForObject(anyString(),eq(Integer.class),eq("journey"),eq("user"))).thenReturn(member?1:0);
        var result=service.execute("journey","user","feedback",new StorefrontCandidateFeedbackService.Request("DISLIKE",old.getFirst(),colorReason?List.of("COLOR"):List.of(),null));
        assertThat(result.attachments().stream().map(x->x.selectionAction().candidateId())).containsExactly(colorReason?"E":"D","B","C");
        assertThat(result.attachments().stream().map(x->x.selectionRank())).containsExactly(1,2,3);
        assertThat(selections.currentRecommendation("user").orElseThrow().options()).hasSize(3);
        assertThat(result.savedLongTerm()).isEqualTo(member);
        if(member && colorReason) {
            var fact=org.mockito.ArgumentCaptor.forClass(FashionPreferenceUpdate.class);
            verify(core).updatePreference(eq("user"),fact.capture());
            assertThat(fact.getValue().dimensionCode()).isEqualTo("COLOR");
            assertThat(fact.getValue().valueCode()).isEqualTo("BLACK");
        } else verifyNoInteractions(core);
        if(member) verify(store).saved("journey","feedback","user");
        if(member && !colorReason) assertThat(result.message()).contains("没有推断颜色或风格偏好");
    }
    @Test void unownedCandidateCannotRecordOrChangeRecommendation() {
        when(turns.timeline("journey")).thenReturn(List.of());
        assertThatThrownBy(()->service.execute("journey","user","feedback",new StorefrontCandidateFeedbackService.Request("DISLIKE",SelectionAction.catalogCandidate("other","secret",1),List.of("COLOR"),null))).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(store,core,candidates);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void exhaustedReplacementRemovesRejectedItemKeepsOtherOptionsAndReportsNoReplacement(boolean onlyOne) throws Exception {
        var old=onlyOne?List.of(SelectionAction.catalogCandidate("batch","A",1)):
            List.of(SelectionAction.catalogCandidate("batch","A",1),SelectionAction.catalogCandidate("batch","B",2));
        when(turns.timeline("journey")).thenReturn(List.of(json.valueToTree(Map.of("attachments",old.stream().map(a->Map.of("selectionAction",a)).toList()))));
        var a=candidate("A","BLACK");var b=candidate("B","BLUE");
        when(candidates.findByCandidateCode("A")).thenReturn(Optional.of(a));when(candidates.findByCandidateCode("B")).thenReturn(Optional.of(b));
        when(candidates.image(b)).thenReturn(Optional.of(new byte[]{1,2}));
        when(candidates.searchWithSemanticQuery(any(),anyString(),anyList())).thenReturn(new FashionDatasetSearchResult(List.of(),"","",0,0,0,0,0,0,false));
        when(preferences.forUser("user")).thenReturn(List.of());
        when(store.find("journey","feedback","user")).thenReturn(new StorefrontCandidateFeedbackStore.Row("feedback","","","[]","[]",null,"ACTIVE",false));
        selections.openRecommendation("user","batch","",old.stream().map(x->new FashionExternalSelectionStore.RecommendationOption(x.ordinal(),x.candidateId())).toList());
        var result=service.execute("journey","user","feedback",new StorefrontCandidateFeedbackService.Request("DISLIKE",old.getFirst(),List.of("COLOR"),null));
        assertThat(result.replacementFound()).isFalse();assertThat(result.message()).contains("已移除","本次检索暂未找到");
        assertThat(result.attachments().stream().map(x->x.selectionAction().candidateId())).doesNotContain("A");
        if(onlyOne){
            assertThat(selections.currentRecommendation("user")).isEmpty();
            when(store.find("journey","feedback","user")).thenReturn(new StorefrontCandidateFeedbackStore.Row("feedback","","","[]",json.writeValueAsString(old),"[]","ACTIVE",false));
            when(turns.timeline("journey")).thenReturn(List.of(
                json.valueToTree(Map.of("attachments",old.stream().map(x->Map.of("selectionAction",x)).toList())),
                json.valueToTree(Map.of("role","assistant","attachments",List.of(),"actions",List.of(Map.of("id","FEEDBACK_UNDO|feedback"))))));
            assertThat(service.details("journey","user")).isEmpty();
        }
        else assertThat(result.attachments().stream().map(x->x.selectionAction().candidateId())).containsExactly("B");
    }
    @Test void lightPoloFeedbackAlsoRemovesOtherLightPolosButKeepsWhiteShirts() {
        var old=List.of(SelectionAction.catalogCandidate("batch","cream",1),SelectionAction.catalogCandidate("batch","white-polo",2),SelectionAction.catalogCandidate("batch","white-shirt",3));
        when(turns.timeline("journey")).thenReturn(List.of(json.valueToTree(Map.of("attachments",old.stream().map(a->Map.of("selectionAction",a)).toList()))));
        var cream=polo("cream","CREAM");var white=polo("white-polo","WHITE");var shirt=candidate("white-shirt","WHITE");
        for(var item:List.of(cream,white,shirt)){when(candidates.findByCandidateCode(item.candidateCode())).thenReturn(Optional.of(item));when(candidates.image(item)).thenReturn(Optional.of(new byte[]{1,2}));}
        when(preferences.forUser("user")).thenReturn(List.of());
        when(candidates.searchWithSemanticQuery(any(),anyString(),anyList())).thenReturn(new FashionDatasetSearchResult(List.of(),"","",0,0,0,0,0,0,false));
        when(store.find("journey","feedback","user")).thenReturn(new StorefrontCandidateFeedbackStore.Row("feedback","","","[]","[]",null,"ACTIVE",false));
        var result=service.execute("journey","user","feedback",new StorefrontCandidateFeedbackService.Request("DISLIKE",old.getFirst(),List.of("COLOR_TONE:LIGHT"),null));
        assertThat(result.attachments().stream().map(x->x.selectionAction().candidateId())).containsExactly("white-shirt");
        assertThat(result.replacementFound()).isFalse();
    }
    private static FashionExternalCandidate polo(String code,String color){return new FashionExternalCandidate(code,code,"TOP","POLO","UNISEX",color,List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,"asset",1,"image/png","","hash");}
    @Test void ownPhotoReplacementKeepsDatasetAssetIdentityForBoardAndTryOn() throws Exception {
        var refs=mock(TemporaryGarmentReferenceStore.class);
        var assets=mock(LocalImageAssetStore.class);
        var ownService=new StorefrontCandidateFeedbackService(store,turns,candidates,selections,
            mock(FashionExternalCompanionRecommendationService.class),refs,assets,preferences,core,json,jdbc);
        var old=List.of(SelectionAction.temporaryExternalCandidate("old-page","A",1),SelectionAction.temporaryExternalCandidate("old-page","B",2));
        when(turns.timeline("journey")).thenReturn(List.of(json.valueToTree(Map.of("attachments",old.stream().map(a->Map.of("selectionAction",a)).toList()))));
        var a=candidate("A","BLACK");var b=candidate("B","BLUE");var replacement=candidate("E","WHITE");
        for(var c:List.of(a,b,replacement)){when(candidates.findByCandidateCode(c.candidateCode())).thenReturn(Optional.of(c));when(candidates.image(c)).thenReturn(Optional.of(new byte[]{1,2}));}
        var bRef=new TemporaryGarmentReferenceStore.ExternalCandidate("B","B","TOP","SHIRT","asset",1,"COMPLEMENT","ACCEPTED");
        var batch=new TemporaryGarmentReferenceStore.ExternalCandidateSession("old-page","anchor","COMPLEMENT","TOP","match","",List.of(bRef),java.time.Instant.now());
        var rebound=new TemporaryGarmentReferenceStore.ExternalCandidateSession("new-page","anchor","COMPLEMENT","TOP","match","",List.of(bRef),java.time.Instant.now());
        when(refs.currentExternalBatch("user",assets)).thenReturn(Optional.of(batch),Optional.of(batch),Optional.of(rebound));
        when(refs.rememberExternalCandidates(eq("user"),eq("anchor"),eq("COMPLEMENT"),eq("TOP"),eq("match"),eq(""),anyList())).thenReturn(true);
        when(preferences.forUser("user")).thenReturn(List.of());
        when(candidates.searchWithSemanticQuery(any(),anyString(),anyList())).thenReturn(new FashionDatasetSearchResult(List.of(replacement),"","",1,1,0,1,0,0,false));
        when(store.find("journey","feedback","user")).thenReturn(new StorefrontCandidateFeedbackStore.Row("feedback","","","[]","[]",null,"ACTIVE",false));
        var result=ownService.execute("journey","user","feedback",new StorefrontCandidateFeedbackService.Request("DISLIKE",old.getFirst(),List.of("COLOR"),null));
        assertThat(result.attachments().stream().map(x->x.selectionAction().candidateId())).containsExactly("E","B");
        org.mockito.ArgumentCaptor<List<TemporaryGarmentReferenceStore.ExternalCandidate>> captured=org.mockito.ArgumentCaptor.forClass(List.class);
        verify(refs).rememberExternalCandidates(eq("user"),eq("anchor"),eq("COMPLEMENT"),eq("TOP"),eq("match"),eq(""),captured.capture());
        assertThat(captured.getValue().getFirst().imageAssetId()).isEqualTo(replacement.imageAssetId());
        assertThat(captured.getValue().getFirst().imageAssetVersion()).isEqualTo(replacement.imageAssetVersion());
        assertThat(captured.getValue().getLast()).isSameAs(bRef);
        verifyNoInteractions(assets,core);
    }
    @Test void colorReasonDoesNotInferStyleFitOrCategory() {
        var result=StorefrontCandidateFeedbackService.reasonPreferences(candidate("A","BLACK"),List.of("COLOR"));
        assertThat(result).hasSize(1);assertThat(result.getFirst().dimensionCode()).isEqualTo("COLOR");
        assertThat(result.getFirst().valueCode()).isEqualTo("BLACK");assertThat(result.getFirst().polarity()).isEqualTo("NEGATIVE");
    }
    @Test void ambiguousStyleAndUnknownMaterialDoNotCreateGuessedPreferences() {
        assertThat(StorefrontCandidateFeedbackService.reasonPreferences(candidate("A","BLACK"),List.of("STYLE","OTHER"))).isEmpty();
        assertThatThrownBy(()->StorefrontCandidateFeedbackService.reasonPreferences(candidate("A","BLACK"),List.of("MATERIAL:COTTON"))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void profileSaveRequiresVerifiedMemberAndExplicitSaveOperation() {
        var row=new StorefrontCandidateFeedbackStore.Row("feedback","{}","[]","[]","[]",null,"ACTIVE",false);
        when(store.find("journey","feedback","storefront:guest:x")).thenReturn(row);
        when(jdbc.queryForObject(anyString(),eq(Integer.class),eq("journey"),eq("storefront:guest:x"))).thenReturn(0);
        assertThatThrownBy(()->service.execute("journey","storefront:guest:x","save",new StorefrontCandidateFeedbackService.Request("SAVE",null,null,"feedback"))).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(core);
    }
    static FashionExternalCandidate candidate(String code,String color) {return new FashionExternalCandidate(code,code,"TOP","SHIRT","UNISEX",color,List.of(),List.of("CASUAL","STREET"),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,"asset",1,"image/png","path","hash",List.of(),Map.of(),Map.of("estimatedHex","#FF6677","confidence",.95));}
}
