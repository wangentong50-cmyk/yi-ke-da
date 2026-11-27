package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.weather.StoreWeatherPolicy;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class StorefrontGuideSemanticRepairTest {
    @Test void unboundedLightPreferenceIsRepairedIntoAnExecutableToneContract()throws Exception{
        var json=new ObjectMapper();var planner=mock(LlmToolRoutePlanner.class);
        var guide=new StorefrontVisualGuideService(mock(JdbcTemplate.class),json,planner,mock(StorefrontTurnStore.class),mock(FashionDatasetCandidateService.class),mock(FashionExternalSelectionStore.class),mock(FashionRecommendationPreferences.class),mock(VisualMemoryPolicyStore.class),mock(StoreWeatherPolicy.class),mock(StorefrontCandidateFeedbackService.class),mock(FashionSearchContextStore.class));
        ReflectionTestUtils.setField(guide,"searchVerifier",new FashionSearchPlanVerifier(planner,json));
        var original=json.readTree("{\"action\":\"PHOTO_CONTINUE\",\"queryUpdateMode\":\"NEW_TARGET\",\"colors\":[],\"query\":{\"category\":\"TOP\",\"preferred\":{\"COLOR_TONE\":\"LIGHT\"}},\"anchorPhotoId\":\"original-photo\"}");
        var repaired=original.deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)repaired.path("query")).set("preferred",json.createObjectNode());
        var light=new com.example.ykdsummer.fashion.domain.ColorConstraint("TOP","LIGHT",com.example.ykdsummer.fashion.domain.ColorConstraint.Operation.INCLUDE,com.example.ykdsummer.fashion.domain.ColorConstraint.Strength.HARD,com.example.ykdsummer.fashion.domain.ColorConstraint.MatchScope.TONE,com.example.ykdsummer.fashion.domain.ColorConstraint.Coverage.PRIMARY,com.example.ykdsummer.fashion.domain.ColorConstraint.Lifetime.TARGET,"浅色上衣",com.example.ykdsummer.fashion.domain.ColorConstraint.Requirement.PREFERRED,true);
        ((com.fasterxml.jackson.databind.node.ObjectNode)repaired).set("colors",json.valueToTree(List.of(light)));
        when(planner.proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),anyString())).thenReturn(Optional.of(repaired));
        when(planner.proposeGuideJson(eq(JsonOutputContract.FILTER_VERIFY),anyString(),anyString())).thenReturn(Optional.of(json.readTree("{\"allowed\":true,\"problem\":\"\",\"updateMode\":\"NEW_TARGET\",\"changedFields\":[],\"clearedFields\":[]}")));
        var budget=new AgentExecutionBudget(8,8);
        try(var owner=RecommendationPreferenceContext.open("owner","journey","request");var quota=AgentExecutionBudgetHolder.open(budget);var colors=EffectiveColorContext.open(EffectiveColorPolicy.empty())){
            var result=guide.validateColorDecisionWithRecovery(new StorefrontTurnStore.Operation("journey","request","MESSAGE","{}","owner"),original,null,"保留我的裤子，找浅色上衣","{}");
            assertThat(result).isNotNull();assertThat(result.path("query").path("preferred").isEmpty()).isTrue();
            assertThat(PlannedColorPolicy.read(result.path("colors"),json)).containsExactly(light);assertThat(budget.correctionsUsed()).isEqualTo(1);
            String evidence="{\"colors\":{\"confidence\":0.95,\"estimatedHex\":\"#333333\"}}";
            assertThat(light.evaluate("TOP","T_SHIRT","CHARCOAL",List.of(),evidence).verdict()).isEqualTo(com.example.ykdsummer.fashion.domain.ColorConstraint.Verdict.REJECT);
            assertThat(light.evaluate("TOP","T_SHIRT","WHITE",List.of(),evidence).verdict()).isEqualTo(com.example.ykdsummer.fashion.domain.ColorConstraint.Verdict.PASS);
        }
    }
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"MINIMAL","CASUAL","BUSINESS"})
    void conflictingHardAndSoftStyleNeedsAnExplicitStrengthDecision(String style)throws Exception{
        var json=new ObjectMapper();var q=json.readValue("{\"category\":\"TOP\",\"style\":\""+style+"\",\"preferred\":{\"STYLE\":\""+style+"\"}}",StorefrontVisualGuideService.Query.class);
        assertThatThrownBy(()->StorefrontVisualGuideService.validatePreferenceStrength(q)).isInstanceOf(PipelineDiagnostics.PlanFieldException.class).hasMessageContaining("硬条件与软偏好");
        var hard=json.valueToTree(q);((com.fasterxml.jackson.databind.node.ObjectNode)hard).remove("preferred");
        assertThatCode(()->StorefrontVisualGuideService.validatePreferenceStrength(json.treeToValue(hard,StorefrontVisualGuideService.Query.class))).doesNotThrowAnyException();
    }
    @Test void successiveDifferentSemanticProblemsUseTheSameBoundedLedgerAndKeepThePhoto()throws Exception{
        var json=new ObjectMapper();var planner=mock(LlmToolRoutePlanner.class);
        var guide=new StorefrontVisualGuideService(mock(JdbcTemplate.class),json,planner,mock(StorefrontTurnStore.class),mock(FashionDatasetCandidateService.class),mock(FashionExternalSelectionStore.class),mock(FashionRecommendationPreferences.class),mock(VisualMemoryPolicyStore.class),mock(StoreWeatherPolicy.class),mock(StorefrontCandidateFeedbackService.class),mock(FashionSearchContextStore.class));
        ReflectionTestUtils.setField(guide,"searchVerifier",new FashionSearchPlanVerifier(planner,json));
        var original=json.readTree("{\"action\":\"PHOTO_CONTINUE\",\"queryUpdateMode\":\"NEW_TARGET\",\"colors\":[],\"query\":{\"category\":\"TOP\",\"style\":\"MINIMAL\",\"preferred\":{\"STYLE\":\"MINIMAL\"},\"palette\":\"LIVELY\",\"outfitCount\":3},\"anchorPhotoId\":\"original-photo\"}");
        var first=original.deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)first.path("query")).put("style","");
        var second=first.deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)second.path("query")).put("palette","");
        when(planner.proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),anyString())).thenReturn(Optional.of(first),Optional.of(second));
        when(planner.proposeGuideJson(eq(JsonOutputContract.FILTER_VERIFY),anyString(),anyString())).thenReturn(Optional.of(json.readTree("{\"allowed\":false,\"problem\":\"旧目标palette不应变成新的硬条件\",\"updateMode\":\"NEW_TARGET\",\"changedFields\":[],\"clearedFields\":[]}")),Optional.of(json.readTree("{\"allowed\":true,\"problem\":\"\",\"updateMode\":\"NEW_TARGET\",\"changedFields\":[],\"clearedFields\":[]}")));
        var budget=new AgentExecutionBudget(8,8);
        try(var owner=RecommendationPreferenceContext.open("owner","journey","request");var quota=AgentExecutionBudgetHolder.open(budget);var colors=EffectiveColorContext.open(EffectiveColorPolicy.empty())){
            var result=guide.validateColorDecisionWithRecovery(new StorefrontTurnStore.Operation("journey","request","MESSAGE","{}","owner"),original,null,"用我自己的裤子搭配三套","{}");
            assertThat(result).isNotNull();assertThat(result.path("query").path("style").asText()).isEmpty();assertThat(result.path("query").path("palette").asText()).isEmpty();assertThat(result.path("query").path("outfitCount").asInt()).isEqualTo(3);assertThat(result.path("anchorPhotoId").asText()).isEqualTo("original-photo");assertThat(budget.correctionsUsed()).isEqualTo(2);
        }
        verify(planner,times(2)).proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),anyString());
    }
    @Test void repairedQueryActuallyReachesVerifierWithoutChangingTheConfirmedPhotoOrTarget()throws Exception{
        var json=new ObjectMapper();var planner=mock(LlmToolRoutePlanner.class);
        var guide=new StorefrontVisualGuideService(mock(JdbcTemplate.class),json,planner,mock(StorefrontTurnStore.class),mock(FashionDatasetCandidateService.class),mock(FashionExternalSelectionStore.class),mock(FashionRecommendationPreferences.class),mock(VisualMemoryPolicyStore.class),mock(StoreWeatherPolicy.class),mock(StorefrontCandidateFeedbackService.class),mock(FashionSearchContextStore.class));
        ReflectionTestUtils.setField(guide,"searchVerifier",new FashionSearchPlanVerifier(planner,json));
        var original=json.readTree("""
          {"action":"PHOTO_CONTINUE","searchScope":"COMPANION","queryUpdateMode":"NEW_TARGET","colors":[],"query":{"category":"TOP","style":"MINIMAL","palette":"LIVELY"},
           "anchorSource":"PHOTO","anchorIntent":"EXPLICIT","anchorEvidence":"我自己照片里面的裤子","anchorPhotoId":"original-photo","anchorGarmentId":"pants-2","anchorReferenceId":"pants-ref"}
          """);
        var corrected=original.deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)corrected).set("query",json.readTree("{\"category\":\"BOTTOM\",\"style\":\"\",\"palette\":\"\"}"));
        ((com.fasterxml.jackson.databind.node.ObjectNode)corrected).put("anchorPhotoId","wrong-photo").put("anchorGarmentId","wrong-top").put("action","SEARCH");
        when(planner.proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),anyString())).thenReturn(Optional.of(corrected));
        var reviewed=new ArrayList<JsonNode>();
        when(planner.proposeGuideJson(eq(JsonOutputContract.FILTER_VERIFY),anyString(),anyString())).thenAnswer(call->{
            var proposal=json.readTree((String)call.getArgument(2)).path("proposal");reviewed.add(proposal.deepCopy());
            return Optional.of(json.readTree(reviewed.size()==1?"{\"allowed\":false,\"problem\":\"旧鲜亮和简约条件不属于新目标\",\"updateMode\":\"NEW_TARGET\",\"changedFields\":[],\"clearedFields\":[]}":"{\"allowed\":true,\"problem\":\"\",\"updateMode\":\"NEW_TARGET\",\"changedFields\":[],\"clearedFields\":[]}"));
        });
        try(var owner=RecommendationPreferenceContext.open("owner","journey","request");var quota=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,8));var colors=EffectiveColorContext.open(EffectiveColorPolicy.empty())){
            var result=guide.validateColorDecisionWithRecovery(new StorefrontTurnStore.Operation("journey","request","MESSAGE","{}","owner"),original,null,"用我自己照片里面的裤子，找三件上衣搭配三套","{}");
            assertThat(result).isNotNull();assertThat(result.path("query").path("style").asText()).isEmpty();assertThat(result.path("query").path("palette").asText()).isEmpty();
            assertThat(result.path("query").path("category").asText()).isEqualTo("TOP");
            for(String field:List.of("action","anchorSource","anchorPhotoId","anchorGarmentId","anchorReferenceId"))assertThat(result.path(field)).isEqualTo(original.path(field));
        }
        assertThat(reviewed).hasSize(2);assertThat(reviewed.get(0).path("query").path("style").asText()).isEqualTo("MINIMAL");assertThat(reviewed.get(1).path("query").path("style").asText()).isEmpty();
        assertThat(original.path("query").path("style").asText()).isEqualTo("MINIMAL");
    }
}
