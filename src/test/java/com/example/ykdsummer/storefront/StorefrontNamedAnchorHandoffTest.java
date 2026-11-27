package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.weather.StoreWeatherPolicy;
import com.fasterxml.jackson.databind.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.jdbc.core.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Uses the current structured contract, including explicit search scope and query-update mode. */
class StorefrontNamedAnchorHandoffTest {
    VisualRecommendationContext visualScope;EffectiveColorContext colorScope;
    @BeforeEach void openRequestScopes(){visualScope=VisualRecommendationContext.open(null);colorScope=EffectiveColorContext.open(EffectiveColorPolicy.empty());}
    @AfterEach void closeRequestScopes(){colorScope.close();visualScope.close();}
    @Test void anIndependentRequestMustNotInheritThePreviouslySelectedTop()throws Exception{
        var d=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree("{\"action\":\"COMPANION_SEARCH\",\"searchScope\":\"COMPANION\",\"anchorIntent\":\"EXPLICIT\",\"anchorEvidence\":\"现在单独找白色长裤\",\"anchorCandidateId\":\"old-top\",\"query\":{\"category\":\"PANTS\",\"color\":\"WHITE\",\"shape\":{\"LENGTH\":\"FULL_LENGTH\"}}}");
        when(planner.proposeGuideJson(eq(JsonOutputContract.GENERIC),anyString(),anyString())).thenReturn(Optional.of(json.readTree("{\"independent\":true,\"confidence\":0.99,\"evidence\":\"单独找白色长裤\"}")));
        var op=new StorefrontTurnStore.Operation("journey","request","MESSAGE","{}","user");
        try(var owner=RecommendationPreferenceContext.open("user","journey","request")){
            var result=guide.normalizeIndependentAnchor(op,d,"现在单独找白色长裤，不用试穿。");
            assertThat(result.path("action").asText()).isEqualTo("SEARCH");assertThat(result.path("anchorCandidateId").asText()).isEmpty();assertThat(result.path("query")).isEqualTo(d.path("query"));
            guide.normalizeIndependentAnchor(op,d,"现在单独找白色长裤，不用试穿。");
        }
        verify(planner,times(1)).proposeGuideJson(eq(JsonOutputContract.GENERIC),anyString(),anyString());
    }
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    StorefrontVisualGuideService guide;LlmToolRoutePlanner planner;StorefrontGarmentHistoryService history;
    FashionDatasetCandidateService catalog;FashionExternalCompanionRecommendationService companion;
    final AtomicReference<StorefrontVisualGuideService.State> saved=new AtomicReference<>();
    @BeforeEach void setup(){
        var jdbc=mock(JdbcTemplate.class);planner=mock(LlmToolRoutePlanner.class);catalog=mock(FashionDatasetCandidateService.class);
        var turns=mock(StorefrontTurnStore.class);when(turns.timeline(anyString())).thenReturn(List.of());
        var feedback=mock(StorefrontCandidateFeedbackService.class);when(feedback.details(anyString(),anyString())).thenReturn(List.of());
        var preferences=mock(FashionRecommendationPreferences.class);when(preferences.forUser("user")).thenReturn(List.of());
        var memory=mock(VisualMemoryPolicyStore.class);when(memory.effective(anyString(),anyList(),anyString())).thenAnswer(a->a.getArgument(1));
        var weather=mock(StoreWeatherPolicy.class);when(weather.current()).thenReturn(new StoreWeatherPolicy.Snapshot("武汉",25,"晴",Instant.now(),Instant.now(),"fixture"));
        when(jdbc.query(anyString(),any(RowMapper.class),eq("journey"),eq("user"))).thenAnswer(a->saved.get()==null?List.of():List.of(saved.get()));
        doAnswer(a->{saved.set(json.readValue((String)a.getArgument(4),StorefrontVisualGuideService.State.class));return 1;}).when(jdbc).update(startsWith("INSERT INTO fashion_visual_guide_state"),any(),any(),any(),any());
        guide=new StorefrontVisualGuideService(jdbc,json,planner,turns,catalog,new FashionExternalSelectionStore(),preferences,memory,weather,feedback,mock(FashionSearchContextStore.class));
        history=mock(StorefrontGarmentHistoryService.class);guide.setGarmentHistory(history);
        companion=mock(FashionExternalCompanionRecommendationService.class);guide.setCompanions(companion);
    }
    FashionExternalCandidate garment(String id,String name,String color){return new FashionExternalCandidate(id,name,"TOP","SHIRT","UNISEX",color,List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,id+"-image",1,"image/png","",id+"-hash");}
    StorefrontVisualGuideService.Result run(String evidence)throws Exception{
        var decision=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree("""
            {"action":"COMPANION_SEARCH","searchScope":"COMPANION","queryUpdateMode":"NEW_TARGET","colors":[],"confidence":0.99,
            "anchorIntent":"EXPLICIT","anchorEvidence":"","experts":[],"clearOccasion":false,"sharedRequirementsChanged":false,
            "query":{"category":"BOTTOM","color":"","fit":"","style":"","pattern":"","appearance":"","occasion":"","offSeason":false,"layering":false,"unverifiable":"","excluded":{},"shape":{},"categories":[],"preferred":{},"palette":"","intent":"保留已点名上衣找裤子","predicates":[]},
            "excludedSource":"NONE","negativeEvidence":"","proposalIndex":-1,"proposalQueryPatch":{},"conflictKey":"","candidateId":"","anchorCandidateId":"one","reasons":[],"question":""}
            """);decision.put("anchorEvidence",evidence);
        when(planner.proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),anyString())).thenReturn(Optional.of(decision));
        try(var owner=RecommendationPreferenceContext.open("user","journey","request")){
            return guide.handle(new StorefrontTurnStore.Operation("journey","request","MESSAGE","{}","user"),"这里面"+evidence+"挺好看的，帮我找条裤子搭配一下。",null).orElseThrow();
        }
    }
    @ParameterizedTest @CsvSource({"棕色衬衫,棕色的这个衬衫,BROWN","蓝色T恤,蓝色的这件T恤,BLUE","绿色上衣,绿色的那个上衣,GREEN","白色衬衫,白色的那件衬衫,WHITE"})
    void namedGarmentKeepsExactIdentityWithoutAnotherCustomerQuestion(String name,String evidence,String color)throws Exception{
        var anchor=garment("one",name,color);when(history.selected("journey","user")).thenReturn(List.of(anchor));when(catalog.findByCandidateCode("one")).thenReturn(Optional.of(anchor));
        when(companion.qualifiedPool(anyString(),anyString(),any(),anyInt(),anySet(),any(),anyList())).thenReturn(new FashionExternalCompanionRecommendationResult("batch",anchor,"BOTTOM",null,"",List.of(),0,0));
        var result=run(evidence);assertThat(result.reply().text()).doesNotContain("想搭哪件","也可以单独挑");
        assertThat(saved.get().anchorCode()).isEqualTo("one");verify(companion).qualifiedPool(eq("user"),eq("BOTTOM"),any(),anyInt(),anySet(),any(),anyList());
    }
    @ParameterizedTest @ValueSource(strings={"MISMATCH","AMBIGUOUS"})
    void wrongColorOrTwoIdenticalNamesStillRequiresClarification(String fault)throws Exception{
        var one=garment("one","棕色衬衫","BROWN");var two=garment("two","棕色衬衫","BROWN");
        when(history.selected("journey","user")).thenReturn(fault.equals("AMBIGUOUS")?List.of(one,two):List.of(one));when(catalog.findByCandidateCode("one")).thenReturn(Optional.of(one));
        var result=run(fault.equals("MISMATCH")?"蓝色的这个衬衫":"棕色的这个衬衫");
        assertThat(result.reply().text()).contains("想搭哪件");verifyNoInteractions(companion);
    }
}
