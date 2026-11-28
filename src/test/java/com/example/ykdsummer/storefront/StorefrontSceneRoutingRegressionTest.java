package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.weather.StoreWeatherPolicy;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StorefrontSceneRoutingRegressionTest {
    private EffectiveColorContext colorScope;
    private VisualRecommendationContext visualScope;

    @org.junit.jupiter.api.BeforeEach
    void openRequestScopes() {
        colorScope=EffectiveColorContext.open(EffectiveColorPolicy.empty());
        visualScope=VisualRecommendationContext.open(null);
    }

    @org.junit.jupiter.api.AfterEach
    void closeRequestScopes() {
        if(visualScope!=null)visualScope.close();
        if(colorScope!=null)colorScope.close();
    }

    @org.junit.jupiter.params.ParameterizedTest @ValueSource(strings={"REPAIRED","REJECTED_AGAIN","UNAVAILABLE","NO_BUDGET","UNCHANGED"})
    void guidePostPlanFeedbackIsBoundedAndCannotChangeTheConfirmedPhoto(String mode)throws Exception{
        var json=new ObjectMapper();var planner=mock(LlmToolRoutePlanner.class);var verifier=mock(FashionSearchPlanVerifier.class);
        var guide=new StorefrontVisualGuideService(mock(JdbcTemplate.class),json,planner,mock(StorefrontTurnStore.class),mock(FashionDatasetCandidateService.class),
            mock(FashionExternalSelectionStore.class),mock(FashionRecommendationPreferences.class),mock(VisualMemoryPolicyStore.class),mock(StoreWeatherPolicy.class),
            mock(StorefrontCandidateFeedbackService.class),mock(FashionSearchContextStore.class));
        org.springframework.test.util.ReflectionTestUtils.setField(guide,"searchVerifier",verifier);
        var original=json.readTree("{\"action\":\"PHOTO_CONTINUE\",\"searchScope\":\"COMPANION\",\"colors\":[],\"query\":{\"category\":\"TOP\"},\"anchorReferenceId\":\"owned-pants\"}");
        var color=json.readTree("{\"category\":\"TOP\",\"value\":\"LIGHT\",\"operation\":\"INCLUDE\",\"strength\":\"HARD\",\"matchScope\":\"TONE\",\"coverage\":\"PRIMARY\",\"lifetime\":\"TARGET\",\"evidence\":\"最好浅色上衣\",\"requirement\":\"PREFERRED\",\"relatedPenalty\":true,\"interpretedAlternatives\":[],\"interpretationFamily\":\"\",\"anyOfGroup\":\"\"}");
        ((com.fasterxml.jackson.databind.node.ArrayNode)original.path("colors")).add(color);
        var repaired=original.deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)repaired).put("anchorReferenceId","wrong-shirt");
        ((com.fasterxml.jackson.databind.node.ObjectNode)repaired.path("query")).put("category","BOTTOM");
        if(!mode.equals("UNCHANGED"))((com.fasterxml.jackson.databind.node.ObjectNode)repaired.path("colors").get(0)).put("strength","SOFT");
        when(planner.proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),anyString())).thenReturn(Optional.of(repaired));
        var rejected=new com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.PlanFieldException("colors","SEMANTIC_REVIEW_REQUIRED","颜色条件有误");
        if(mode.equals("UNAVAILABLE"))when(verifier.verify(anyString(),any(),any())).thenThrow(new FashionSearchPlanVerifier.Unavailable("provider unavailable"));
        else if(mode.equals("REPAIRED"))when(verifier.verify(anyString(),any(),any())).thenThrow(rejected).thenReturn(new FashionSearchPlanVerifier.Verification("CONTINUE",Set.of(),Set.of()));
        else when(verifier.verify(anyString(),any(),any())).thenThrow(rejected);
        var budget=new com.example.ykdsummer.ai.orchestration.AgentExecutionBudget(8,8);
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");
            var quota=com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder.open(budget)){
            if(mode.equals("NO_BUDGET"))for(int i=0;i<3;i++)assertThat(budget.tryReserveCorrection("fixture","different-"+i,"unique-"+i,false)).isTrue();
            var result=guide.validateColorDecisionWithRecovery(new StorefrontTurnStore.Operation("journey","request","MESSAGE","{}","user"),original,null,"保留照片里的裤子，最好浅色上衣","{}");
            if(mode.equals("REPAIRED")){
                assertThat(result.path("anchorReferenceId").asText()).isEqualTo("owned-pants");
                assertThat(result.path("query")).isEqualTo(original.path("query"));
                assertThat(result.path("colors").get(0).path("requirement").asText()).isEqualTo("PREFERRED");
                assertThat(result.path("colors").get(0).path("strength").asText()).isEqualTo("SOFT");
            }
            else assertThat(result).isNull();
        }
        verify(planner,times(mode.equals("REJECTED_AGAIN")?2:Set.of("REPAIRED","UNCHANGED").contains(mode)?1:0)).proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),anyString());
        verify(verifier,times(mode.equals("REPAIRED")||mode.equals("REJECTED_AGAIN")?2:1)).verify(anyString(),any(),any());
    }
    @ParameterizedTest @ValueSource(strings={"换成出去玩、鲜亮有活力的一套","重新给我找通勤穿搭","再找一套，和刚才条件一样"})
    void emptyCategoryInAWholeOutfitSheetIsNeverProofOfAPhotoWorkflow(String raw) throws Exception {
        var json=new ObjectMapper();var jdbc=mock(JdbcTemplate.class);var planner=mock(LlmToolRoutePlanner.class);
        var turns=mock(StorefrontTurnStore.class);var catalog=mock(FashionDatasetCandidateService.class);var selections=mock(FashionExternalSelectionStore.class);
        var feedback=mock(StorefrontCandidateFeedbackService.class);when(feedback.details(anyString(),anyString())).thenReturn(List.of());
        when(turns.timeline(anyString())).thenReturn(List.of());
        var query=new StorefrontVisualGuideService.Query("","","","","","","",false,false,"");
        var state=new StorefrontVisualGuideService.State("previous",query,null,false,List.of(),List.of(),Set.of(),List.of());
        when(jdbc.query(anyString(),any(RowMapper.class),eq("journey"),eq("user"))).thenReturn(List.of(state));
        when(planner.proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),anyString()))
            .thenReturn(Optional.of(json.readTree("{\"action\":\"OTHER\",\"searchScope\":\"FULL_OUTFIT\",\"colors\":[],\"confidence\":0.99}")));
        var guide=new StorefrontVisualGuideService(jdbc,json,planner,turns,catalog,selections,mock(FashionRecommendationPreferences.class),mock(VisualMemoryPolicyStore.class),mock(StoreWeatherPolicy.class),feedback,mock(FashionSearchContextStore.class));
        try(var owner=RecommendationPreferenceContext.open("user","journey","request")) {
            assertThat(guide.handle(new StorefrontTurnStore.Operation("journey","request","MESSAGE","{}","user"),raw,null)).isEmpty();
        }
        verify(planner).proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),anyString());
        verify(planner,never()).proposeGuideJson(eq(JsonOutputContract.PHOTO_REQUIREMENTS),anyString(),anyString());
    }
}
