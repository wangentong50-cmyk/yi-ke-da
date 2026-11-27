package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.JsonOutputContract;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.mockito.ArgumentCaptor;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Deterministic injected model faults and real workflow boundaries; no external models or images. */
class StorefrontScenarioRegressionTest {
    private StorefrontVisualGuideServiceTest active;
    private StorefrontVisualGuideServiceTest fixture(){if(active!=null)active.teardown();active=new StorefrontVisualGuideServiceTest();active.setup();return active;}
    @org.junit.jupiter.api.AfterEach void cleanup(){if(active!=null){active.teardown();active=null;}}
    @ParameterizedTest @ValueSource(strings={"COAT","JACKET","DENIM_JACKET","OUTERWEAR"})
    void namedBottomAnchorCanBePairedWithExplicitOuterwear(String category)throws Exception {
        var f=fixture();var anchor=f.retainedAnchor("BOTTOM");
        var companions=mock(FashionExternalCompanionRecommendationService.class);f.service.setCompanions(companions);
        when(companions.qualifiedPool(anyString(),anyString(),any(),anyInt(),anySet(),any(),anyList())).thenReturn(
            new FashionExternalCompanionRecommendationResult("batch",anchor,"OUTERWEAR",null,"",List.of(),0,0));
        f.decision("COMPANION_SEARCH","{\"category\":\""+category+"\",\"color\":\"BLACK\"}",
            ",\"anchorCandidateId\":\"kept\",\"anchorIntent\":\"EXPLICIT\",\"anchorEvidence\":\"保留衣服\"");
        var result=f.run("保留衣服，搭一件黑色外套");assertThat(result).isNotNull();
        assertThat(f.state.get()).isNotNull();assertThat(f.state.get().query().category()).isEqualTo(category);
        assertThat(f.state.get().anchorCode()).isEqualTo("kept");assertThat(f.state.get().query().color()).isEqualTo("BLACK");
        verify(companions).qualifiedPool(eq("user"),eq(category),any(),eq(24),anySet(),any(),anyList());
    }
    @ParameterizedTest @ValueSource(strings={"TOP","BOTTOM","OUTERWEAR"})
    void wrongOtherCannotSkipTheShoppingAnchorQuestion(String anchor)throws Exception {
        var f=fixture();f.retainedAnchor(anchor);f.photoForClarification(anchor);
        String target=anchor.equals("BOTTOM")?"TOP":"BOTTOM";
        when(f.planner.proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),anyString())).thenReturn(
            Optional.of(f.json.readTree("{\"action\":\"OTHER\",\"confidence\":0.99,\"searchScope\":\"SINGLE_ITEM\"}")),
            Optional.of(f.json.readTree("{\"action\":\"SEARCH\",\"confidence\":0.99,\"searchScope\":\"SINGLE_ITEM\",\"colors\":[],\"query\":{\"category\":\""+target+"\"}}")));
        assertThat(f.run("想再看看衣服").reply().actions()).hasSize(4);
        verify(f.planner,times(2)).proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),anyString());
        verify(f.candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @ParameterizedTest @ValueSource(booleans={true,false})
    void fullIndependentQuoteNeedsASeparateCurrentMessageSemanticCheck(boolean verified)throws Exception {
        var f=fixture();f.retainedAnchor("TOP");f.photoForClarification("TOP");
        when(f.planner.proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),anyString())).thenReturn(Optional.of(f.json.readTree(
            "{\"action\":\"SEARCH\",\"confidence\":0.99,\"searchScope\":\"SINGLE_ITEM\",\"colors\":[],\"anchorIntent\":\"INDEPENDENT\",\"anchorEvidence\":\"单独挑个裤子\",\"query\":{\"category\":\"BOTTOM\"}}")));
        when(f.planner.proposeGuideJson(eq(JsonOutputContract.GENERIC),anyString(),anyString())).thenReturn(Optional.of(f.json.readTree(
            "{\"independent\":"+verified+",\"confidence\":0.99,\"evidence\":\"单独挑个裤子\"}")));
        var result=f.run("单独挑个裤子");
        verify(f.planner).proposeGuideJson(eq(JsonOutputContract.GENERIC),anyString(),anyString());
        if(verified) {assertThat(f.state.get().anchorCode()).isEmpty();verify(f.candidates).searchWithSemanticQuery(any(),anyString(),anyList());}
        else {assertThat(result.reply().actions()).hasSize(4);verify(f.candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());}
    }
    @ParameterizedTest @ValueSource(ints={0,1,2})
    void answeringAnAnchorQuestionMayAddConditionsWithoutDroppingSavedRequirements(int choice)throws Exception {
        var f=fixture();var retained=f.retainedAnchor("TOP");var photo=f.photoForClarification("TOP");
        var companions=mock(FashionExternalCompanionRecommendationService.class);f.service.setCompanions(companions);
        when(companions.qualifiedPool(anyString(),anyString(),any(),anyInt(),anySet(),any(),anyList())).thenReturn(
            new FashionExternalCompanionRecommendationResult("batch",retained,"BOTTOM",null,"",List.of(),0,0));
        var own=mock(StorefrontOwnClothesService.class);f.service.setOwnClothes(own);
        when(own.recommendConfirmedReference(anyString(),any(),anyString(),anyString(),any())).thenReturn(
            new com.example.ykdsummer.localchat.LocalChatWorkflowActionService.Result(true,"ok",new com.example.ykdsummer.bot.service.ILinkReply.Text("照片搭配"),200));
        f.decision("SEARCH","{\"category\":\"BOTTOM\",\"occasion\":\"COMMUTE\",\"pattern\":\"SOLID\",\"excluded\":{\"COLOR\":[\"GRAY\"]}}",
            ",\"excludedSource\":\"CURRENT_MESSAGE\",\"negativeEvidence\":\"不要灰色\"");
        assertThat(f.run("通勤裤子，纯色，不要灰色").reply().actions()).hasSize(4);
        f.decision("APPROVE","{}",",\"proposalIndex\":"+choice+",\"proposalQueryPatch\":{\"color\":\"BLACK\",\"fit\":\"LOOSE\"}");
        f.run("搭这件，黑色宽松的");
        var q=f.state.get().query();assertThat(q.color()).isEqualTo("BLACK");assertThat(q.fit()).isEqualTo("RELAXED");
        assertThat(q.occasion()).isEqualTo("COMMUTE");assertThat(q.pattern()).isEqualTo("SOLID");
        assertThat(q.excluded()).containsEntry("COLOR",List.of("GRAY"));
        if(choice==1)verify(own).recommendConfirmedReference(eq("user"),eq(photo),anyString(),contains("BLACK"),any());
        else if(choice==0)verify(companions).qualifiedPool(anyString(),eq("BOTTOM"),any(),anyInt(),anySet(),any(),anyList());
        else verify(f.candidates).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @ParameterizedTest @ValueSource(strings={"{\"excluded\":{\"COLOR\":[\"BLACK\"]}}","{\"category\":\"TOP\"}","{\"color\":\"灰色\"}","{\"unverifiable\":\"必须纯棉\"}"})
    void invalidOrUnprovenAnswerPatchCannotStartAnyRetrieval(String patch)throws Exception {
        var f=fixture();f.retainedAnchor("TOP");f.photoForClarification("TOP");
        f.decision("SEARCH","{\"category\":\"BOTTOM\"}","");f.run("挑条裤子");
        f.decision("APPROVE","{}",",\"proposalIndex\":0,\"proposalQueryPatch\":"+patch);
        assertThat(f.run("搭刚选的那件")).isNotNull();
        verify(f.candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    @ParameterizedTest @ValueSource(strings={"SEARCH","COMPANION_SEARCH","PHOTO_CONTINUE","NEXT_BATCH","CLARIFY"})
    void lowConfidenceAnchorAmbiguityAsksWithoutASecondModelCall(String action)throws Exception {
        var f=fixture();f.retainedAnchor("TOP");f.photoForClarification("TOP");
        String scope=action.equals("COMPANION_SEARCH")?"COMPANION":action.equals("CLARIFY")?"NONE":"SINGLE_ITEM";
        when(f.planner.proposeGuideJson(any(JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(f.json.readTree(
            "{\"action\":\""+action+"\",\"confidence\":0.72,\"searchScope\":\""+scope+"\",\"colors\":[],\"query\":{\"category\":\"BOTTOM\"}}")));
        assertThat(f.run("挑条裤子").reply().actions()).hasSize(4);
        verify(f.planner,times(1)).proposeGuideJson(any(JsonOutputContract.class),anyString(),anyString());
        verify(f.candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());
    }
    static Stream<Arguments> ambiguousCases() {
        var values=new ArrayList<Arguments>();
        for(String action:List.of("SEARCH","COMPANION_SEARCH","PHOTO_CONTINUE","NEXT_BATCH","CLARIFY"))
            for(String anchor:List.of("TOP","BOTTOM","OUTERWEAR"))
                for(int choice=0;choice<3;choice++)
                    for(boolean filters:List.of(false,true))values.add(Arguments.of(action,anchor,choice,filters));
        return values.stream();
    }
    @ParameterizedTest(name="{0} retained={1} choice={2} filters={3}") @MethodSource("ambiguousCases")
    void everySearchProposalMustConfirmBeforeExecutingTheOwnedChoice(String action,String anchor,int choice,boolean filters)throws Exception {
        var f=fixture();var retained=f.retainedAnchor(anchor);var photo=f.photoForClarification(anchor);
        String target=anchor.equals("BOTTOM")?"TOP":"BOTTOM";
        var companions=mock(FashionExternalCompanionRecommendationService.class);f.service.setCompanions(companions);
        when(companions.qualifiedPool(anyString(),eq(target),any(),anyInt(),anySet(),any(),anyList())).thenReturn(
            new FashionExternalCompanionRecommendationResult("batch",retained,target,null,"",List.of(),0,0));
        var own=mock(StorefrontOwnClothesService.class);f.service.setOwnClothes(own);
        when(own.recommendConfirmedReference(eq("user"),eq(photo),anyString(),anyString(),any())).thenReturn(
            new com.example.ykdsummer.localchat.LocalChatWorkflowActionService.Result(true,"ok",new com.example.ykdsummer.bot.service.ILinkReply.Text("按照片继续"),200));
        String raw="挑个"+(target.equals("TOP")?"上衣":"裤子")+(filters?"，宽松的，不要灰色":"");
        f.decision(action,"{\"category\":\""+target+"\""+(filters?",\"fit\":\"LOOSE\",\"excluded\":{\"COLOR\":[\"GRAY\"]}":"")+"}",
            ",\"anchorIntent\":\"EXPLICIT\",\"anchorEvidence\":\"保留衣服\",\"anchorCandidateId\":\"kept\""+
            (filters?",\"excludedSource\":\"CURRENT_MESSAGE\",\"negativeEvidence\":\"不要灰色\"":""));
        var question=f.run(raw);
        assertThat(question.reply().actions()).hasSize(4);assertThat(question.reply().attachments()).isEmpty();
        verify(f.candidates,never()).searchWithSemanticQuery(any(),anyString(),anyList());verifyNoInteractions(companions,own);
        verify(f.selections,never()).selectAnchor(anyString(),any());
        var answer=StorefrontScenarioLiveTest.press(f,question.reply().actions().get(choice).id());assertThat(answer).isNotNull();
        assertThat(f.state.get().query().category()).isEqualTo(target);
        if(filters) {assertThat(f.state.get().query().fit()).isEqualTo("RELAXED");assertThat(f.state.get().query().excluded()).containsEntry("COLOR",List.of("GRAY"));}
        switch(choice) {
            case 0 -> {assertThat(f.state.get().anchorCode()).isEqualTo("kept");verify(companions).qualifiedPool(eq("user"),eq(target),any(),eq(24),anySet(),any(),anyList());verifyNoInteractions(own);}
            case 1 -> {assertThat(f.state.get().anchorCode()).isEmpty();verify(own).recommendConfirmedReference(eq("user"),eq(photo),anyString(),anyString(),any());verifyNoInteractions(companions);}
            case 2 -> {assertThat(f.state.get().anchorCode()).isEmpty();verify(f.candidates).searchWithSemanticQuery(any(),anyString(),anyList());verifyNoInteractions(companions,own);}
            default -> throw new AssertionError(choice);
        }
        verify(f.memory,never()).transition(any(),any(),any(),any(),any(),any(),any());
    }
    static Stream<Arguments> categories() {
        var rows=new ArrayList<Arguments>();
        for(String category:StorefrontVisualGuideService.CATEGORY_CATALOG.keySet()) {
            String family=Set.of("BOTTOM","PANTS","JEANS","SHORTS","DENIM_SHORTS","CASUAL_PANTS","CARGO_PANTS","TROUSERS","SWEATPANTS","STRAIGHT_PANTS","LEGGINGS","SKIRT").contains(category)?"BOTTOM":
                Set.of("OUTERWEAR","JACKET","DENIM_JACKET","COAT","BLAZER","DOWN_JACKET","TRENCH_COAT","WINDBREAKER").contains(category)?"OUTERWEAR":
                Set.of("ONE_PIECE","DRESS","JUMPSUIT","ROMPER").contains(category)?"ONE_PIECE":"TOP";
            rows.add(Arguments.of(category,family));
        }return rows.stream();
    }
    @ParameterizedTest @MethodSource("categories")
    void everyCatalogCategoryKeepsItsRoleAcrossQuerySerializationAndRelaxation(String category,String family)throws Exception {
        var f=fixture();
        var q=f.json.readValue("{\"category\":\""+category+"\",\"color\":\"BLUE\",\"fit\":\"LOOSE\"}",StorefrontVisualGuideService.Query.class);
        assertThat(StorefrontVisualGuideService.parent(q.category())).isEqualTo(family);
        var restored=f.json.readValue(f.json.writeValueAsString(q),StorefrontVisualGuideService.Query.class);
        assertThat(restored).isEqualTo(q);assertThat(restored.changed("CATEGORY",family).color()).isEqualTo("BLUE");
    }
    static Stream<String> colors(){return FashionColorTaxonomy.shades().keySet().stream();}
    @ParameterizedTest @MethodSource("colors")
    void everyFineShadeIsDeliveredToSemanticsAndRetainedBySearch(String color)throws Exception {
        var f=fixture();f.decision("SEARCH","{\"category\":\"TOP\",\"color\":\""+color+"\"}","");
        assertThat(f.run("单独挑"+FashionColorTaxonomy.label(color)+"上衣")).isNotNull();
        assertThat(f.state.get().query().color()).isEqualTo(color);
        var data=ArgumentCaptor.forClass(String.class);
        verify(f.planner).proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),data.capture());
        assertThat(f.json.readTree(data.getValue()).path("colorCatalog").path(color).asText()).isEqualTo(FashionColorTaxonomy.label(color));
    }
}
