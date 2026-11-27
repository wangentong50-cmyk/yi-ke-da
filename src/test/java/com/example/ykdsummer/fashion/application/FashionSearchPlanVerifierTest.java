package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.domain.FashionGarmentRequirement;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class FashionSearchPlanVerifierTest {
    @Test void usingSavedPreferencesIsNotDescribedAsWritingThem()throws Exception{
        when(planner.proposeGuideJson(eq(JsonOutputContract.FILTER_VERIFY),anyString(),anyString())).thenAnswer(call->{
            assertThat((String)call.getArgument(1)).contains("是在读取已保存偏好","并非要求新增或修改偏好","后端按账户和品类执行");
            return Optional.of(json.readTree(review("NEW_TARGET","[]")));
        });
        try(var scope=RecommendationPreferenceContext.open("storefront:test","j","r")){
            assertThat(verifier.verify("按我的长期偏好找上衣",Map.of("query",Map.of("category","TOP")),Map.of()).newTarget()).isTrue();
        }
    }
    @Test void firstSearchLifecycleComesFromSavedStateNotTheWordsAnotherBatch()throws Exception{
        when(planner.proposeGuideJson(eq(JsonOutputContract.FILTER_VERIFY),anyString(),anyString())).thenAnswer(call->{
            var input=json.readTree((String)call.getArgument(2));assertThat(input.path("backendLifecycle").path("hasPreviousSearch").asBoolean(true)).isFalse();
            assertThat((String)call.getArgument(1)).contains("换一批","绝不等于允许重复","没有任何旧检索任务");
            return Optional.of(json.readTree(review("CONTINUE","[]")));
        });
        try(var scope=RecommendationPreferenceContext.open("storefront:test","j","first")){
            assertThat(verifier.verify("换一批灰色或棕色裤子",Map.of("query",Map.of("category","PANTS")),Map.of()).newTarget()).isTrue();
        }
    }
    @Test void fullOutfitReviewDoesNotRequireQueryOnlyFieldsAndDecidesItsOwnTransition()throws Exception {
        var p=SearchEvidenceMatrixTest.plan(List.of(new FashionGarmentRequirement("TOP","TOP","",List.of()),new FashionGarmentRequirement("BOTTOM","BOTTOM","",List.of())),List.of());
        var oldTarget=new com.example.ykdsummer.fashion.domain.ColorConstraint("PANTS","GRAY",com.example.ykdsummer.fashion.domain.ColorConstraint.Operation.INCLUDE,com.example.ykdsummer.fashion.domain.ColorConstraint.Strength.HARD,com.example.ykdsummer.fashion.domain.ColorConstraint.MatchScope.SHADE,com.example.ykdsummer.fashion.domain.ColorConstraint.Coverage.PRIMARY,com.example.ykdsummer.fashion.domain.ColorConstraint.Lifetime.TARGET,"灰色裤子");
        var exclusion=new com.example.ykdsummer.fashion.domain.ColorConstraint("TOP","BLACK",com.example.ykdsummer.fashion.domain.ColorConstraint.Operation.EXCLUDE,com.example.ykdsummer.fashion.domain.ColorConstraint.Strength.HARD,com.example.ykdsummer.fashion.domain.ColorConstraint.MatchScope.SHADE,com.example.ykdsummer.fashion.domain.ColorConstraint.Coverage.PRIMARY,com.example.ykdsummer.fashion.domain.ColorConstraint.Lifetime.JOURNEY,"本次对话不要黑色上衣");
        when(planner.proposeGuideJson(eq(JsonOutputContract.PLAN_FILTER_VERIFY),anyString(),anyString())).thenAnswer(call->{
            String system=call.getArgument(1);
            assertThat(system).contains("没有query、outfitCount或updateMode字段","updateMode是你本次核验返回的执行决策","不得因计划没有query.outfitCount而拒绝");
            var input=json.readTree((String)call.getArgument(2));
            assertThat(input.path("proposal").has("query")).isFalse();
            assertThat(input.path("colorEffects").path("REFINE").size()).isEqualTo(2);
            var next=input.path("colorEffects").path("NEW_TARGET");
            assertThat(next.size()).isEqualTo(1);assertThat(next.get(0).path("value").asText()).isEqualTo("BLACK");assertThat(next.get(0).path("operation").asText()).isEqualTo("EXCLUDE");
            return Optional.of(json.readTree(review("NEW_TARGET","[\"colors\",\"garments\"]")));
        });
        try(var scope=RecommendationPreferenceContext.open("storefront:test","j","r");var colors=EffectiveColorContext.open(new EffectiveColorPolicy(List.of(oldTarget,exclusion)))) {
            assertThat(verifier.verify("先不用本人衣物，推荐三套完整搭配",p,Map.of("category","PANTS")).newTarget()).isTrue();
        }
    }
    @Test void reviewerSeesTheActualPostRemovalPolicyInsteadOfGuessingFromTheOldDarkTarget() throws Exception {
        var dark=new com.example.ykdsummer.fashion.domain.ColorConstraint("TOP","DARK",com.example.ykdsummer.fashion.domain.ColorConstraint.Operation.INCLUDE,com.example.ykdsummer.fashion.domain.ColorConstraint.Strength.SOFT,com.example.ykdsummer.fashion.domain.ColorConstraint.MatchScope.TONE,com.example.ykdsummer.fashion.domain.ColorConstraint.Coverage.PRIMARY,com.example.ykdsummer.fashion.domain.ColorConstraint.Lifetime.TARGET,"最好深色",com.example.ykdsummer.fashion.domain.ColorConstraint.Requirement.PREFERRED,true);
        var remove=new com.example.ykdsummer.fashion.domain.ColorConstraint("TOP","DARK",com.example.ykdsummer.fashion.domain.ColorConstraint.Operation.REMOVE,com.example.ykdsummer.fashion.domain.ColorConstraint.Strength.SOFT,com.example.ykdsummer.fashion.domain.ColorConstraint.MatchScope.TONE,com.example.ykdsummer.fashion.domain.ColorConstraint.Coverage.PRIMARY,com.example.ykdsummer.fashion.domain.ColorConstraint.Lifetime.TARGET,"换成鲜亮一点",com.example.ykdsummer.fashion.domain.ColorConstraint.Requirement.PREFERRED,true);
        var p=SearchEvidenceMatrixTest.plan(List.of(new FashionGarmentRequirement("TOP","TOP","",List.of()),new FashionGarmentRequirement("BOTTOM","BOTTOM","",List.of())),List.of(remove));
        when(planner.proposeGuideJson(eq(JsonOutputContract.PLAN_FILTER_VERIFY),anyString(),anyString())).thenAnswer(call->{
            var input=json.readTree((String)call.getArgument(2));
            assertThat(input.path("activeColors").get(0).path("value").asText()).isEqualTo("DARK");
            assertThat(input.path("colorEffects").path("REFINE").isEmpty()).isTrue();
            return Optional.of(json.readTree(review("REFINE","[\"colors\"]")));
        });
        try(var scope=RecommendationPreferenceContext.open("storefront:test","j","r");var colors=EffectiveColorContext.open(new EffectiveColorPolicy(List.of(dark)))) {
            verifier.verify("换成鲜亮一点",p,Map.of());
        }
    }
    @Test void queryIsNotReverifiedAfterCommittingItsOwnColorPolicy() throws Exception {
        when(planner.proposeGuideJson(eq(JsonOutputContract.FILTER_VERIFY),anyString(),anyString())).thenReturn(Optional.of(json.readTree(review("NEW_TARGET","[\"colors\"]"))));
        var proposal=Map.of("query",Map.of("category","JEANS","color","BLUE"));
        try(var scope=RecommendationPreferenceContext.open("storefront:test","j","r");var colors=EffectiveColorContext.open(EffectiveColorPolicy.empty())) {
            verifier.verify("蓝色牛仔裤",proposal,Map.of());
            EffectiveColorContext.replacePlanned(EffectiveColorPolicy.fromQuery(Map.of("category","JEANS","color","BLUE")));
            verifier.verify("蓝色牛仔裤",proposal,Map.of());
        }
        verify(planner,times(1)).proposeGuideJson(eq(JsonOutputContract.FILTER_VERIFY),anyString(),anyString());
    }
    final ObjectMapper json=new ObjectMapper();
    final LlmToolRoutePlanner planner=mock(LlmToolRoutePlanner.class);
    final FashionSearchPlanVerifier verifier=new FashionSearchPlanVerifier(planner,json);
    String review(String mode,String fields){return "{\"allowed\":true,\"problem\":\"\",\"updateMode\":\""+mode+"\",\"changedFields\":"+fields+",\"clearedFields\":[]}";}
    @Test void wholePlanUsesItsOwnFieldsAndOneVerificationForTheSameCandidate() throws Exception {
        var p=SearchEvidenceMatrixTest.plan(List.of(new FashionGarmentRequirement("TOP","TOP","上衣",List.of()),new FashionGarmentRequirement("BOTTOM","PANTS","裤子",List.of())),List.of());
        when(planner.proposeGuideJson(eq(JsonOutputContract.PLAN_FILTER_VERIFY),anyString(),anyString())).thenReturn(Optional.of(json.readTree(review("NEW_TARGET","[\"garments\",\"hard\",\"soft\",\"colors\"]"))));
        try(var scope=RecommendationPreferenceContext.open("storefront:test","j","r")) {
            assertThat(verifier.verify("上衣配裤子",p,Map.of()).changedFields()).contains("garments","soft");
            verifier.verify("上衣配裤子",p,Map.of("category","TOP"));
        }
        verify(planner,times(1)).proposeGuideJson(eq(JsonOutputContract.PLAN_FILTER_VERIFY),anyString(),anyString());
        verify(planner,never()).proposeGuideJson(eq(JsonOutputContract.FILTER_VERIFY),anyString(),anyString());
    }
    @Test void queryAndPlanFieldListsCannotBeMixed() throws Exception {
        when(planner.proposeGuideJson(eq(JsonOutputContract.FILTER_VERIFY),anyString(),anyString())).thenReturn(Optional.of(json.readTree(review("REFINE","[\"garments\"]"))));
        try(var scope=RecommendationPreferenceContext.open("storefront:test","j","r")) {
            assertThatThrownBy(()->verifier.verify("换一批",Map.of("query",Map.of("category","TOP")),Map.of())).isInstanceOf(FashionSearchPlanVerifier.Unavailable.class);
        }
    }
    @Test void technicalFailureDoesNotBecomeCustomerAmbiguity() {
        when(planner.proposeGuideJson(any(JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.empty());
        try(var scope=RecommendationPreferenceContext.open("storefront:test","j","r")) {
            assertThatThrownBy(()->verifier.verify("白上衣深裤子",Map.of(),Map.of())).isInstanceOf(FashionSearchPlanVerifier.Unavailable.class).hasMessageContaining("不是没有商品或用户条件不全");
        }
    }
    @Test void explicitSemanticRejectionStillStopsExecution() throws Exception {
        when(planner.proposeGuideJson(any(JsonOutputContract.class),anyString(),anyString())).thenReturn(Optional.of(json.readTree("{\"allowed\":false,\"problem\":\"否定被反转\",\"updateMode\":\"REFINE\",\"changedFields\":[],\"clearedFields\":[]}")));
        try(var scope=RecommendationPreferenceContext.open("storefront:test","j","r")) {
            assertThatThrownBy(()->verifier.verify("不要黑色",Map.of(),Map.of())).hasMessageContaining("否定被反转");
        }
    }
    @Test void clearingAnAllowedFieldDoesNotNeedDuplicateChangedDeclaration() throws Exception {
        when(planner.proposeGuideJson(eq(JsonOutputContract.FILTER_VERIFY),anyString(),anyString())).thenReturn(Optional.of(json.readTree("{\"allowed\":true,\"problem\":\"\",\"updateMode\":\"NEW_TARGET\",\"changedFields\":[\"colors\"],\"clearedFields\":[\"category\"]}")));
        try(var scope=RecommendationPreferenceContext.open("storefront:test","j","r")) {
            var result=verifier.verify("换个任务",Map.of(),Map.of());assertThat(result.changedFields()).contains("category","colors");assertThat(result.clearedFields()).containsExactly("category");
        }
    }
    @Test void crossSlotPrimaryPlanCannotBeRevertedByAnEmptyContinueMask()throws Exception {
        var p=SearchEvidenceMatrixTest.plan(List.of(new FashionGarmentRequirement("TOP","TOP","上衣",List.of())),List.of());
        when(planner.proposeGuideJson(eq(JsonOutputContract.PLAN_FILTER_VERIFY),anyString(),anyString())).thenReturn(Optional.of(json.readTree(review("CONTINUE","[]"))));
        try(var scope=RecommendationPreferenceContext.open("storefront:test","j","r")) {
            assertThat(verifier.verify("保留裤子，找上衣",p,Map.of("query",Map.of("category","PANTS"))).newTarget()).isTrue();
        }
        verify(planner).proposeGuideJson(eq(JsonOutputContract.PLAN_FILTER_VERIFY),anyString(),anyString());
    }

}
