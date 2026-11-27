package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.weather.StoreWeatherPolicy;
import com.fasterxml.jackson.databind.*;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StorefrontPhotoColorContractRepairTest {
    @ParameterizedTest @CsvSource({"DARK,false","LIGHT,false","DARK,true","LIGHT,true"})
    void equivalentLegacyToneIsRemovedWithoutChangingTheConfirmedPhotoOrTarget(String tone,boolean repair)throws Exception{
        var json=new ObjectMapper();var planner=mock(LlmToolRoutePlanner.class);
        var guide=new StorefrontVisualGuideService(mock(JdbcTemplate.class),json,planner,mock(StorefrontTurnStore.class),mock(FashionDatasetCandidateService.class),
            mock(FashionExternalSelectionStore.class),mock(FashionRecommendationPreferences.class),mock(VisualMemoryPolicyStore.class),mock(StoreWeatherPolicy.class),
            mock(StorefrontCandidateFeedbackService.class),mock(FashionSearchContextStore.class));
        String evidence=tone.equals("DARK")?"深色的牛仔裤":"浅色的牛仔裤";
        var original=json.readTree("""
            {"action":"PHOTO_CONTINUE","searchScope":"COMPANION","anchorReferenceId":"owned-top","anchorPhotoId":"original-photo",
             "query":{"category":"JEANS","color":"","palette":"%s"},"colors":[
             {"category":"JEANS","value":"%s","operation":"INCLUDE","strength":"HARD","matchScope":"TONE","coverage":"PRIMARY",
              "lifetime":"TARGET","evidence":"%s","requirement":"PREFERRED","relatedPenalty":true,"interpretedAlternatives":[],"interpretationFamily":"","anyOfGroup":""}]}
            """.formatted(tone,repair?"DENIM_BLUE":tone,evidence));
        var repaired=original.deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)repaired.path("colors").get(0)).put("value",tone);
        ((com.fasterxml.jackson.databind.node.ObjectNode)repaired).put("anchorReferenceId","wrong-garment");
        ((com.fasterxml.jackson.databind.node.ObjectNode)repaired.path("query")).put("category","TOP");
        when(planner.proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),anyString())).thenReturn(Optional.of(repaired));
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var quota=AgentExecutionBudgetHolder.open(new AgentExecutionBudget(8,8));
            var colors=EffectiveColorContext.open(EffectiveColorPolicy.empty())){
            var result=guide.validateColorDecisionWithRecovery(new StorefrontTurnStore.Operation("journey","request","MESSAGE","{}","user"),original,null,
                "保留我照片里的上衣，帮我搭配"+evidence,"{}");
            assertThat(result).isNotNull();assertThat(result.path("query").path("palette").asText()).isEmpty();
            assertThat(result.path("query").path("category").asText()).isEqualTo("JEANS");
            assertThat(result.path("anchorReferenceId")).isEqualTo(original.path("anchorReferenceId"));
            assertThat(result.path("anchorPhotoId")).isEqualTo(original.path("anchorPhotoId"));
            assertThat(original.path("query").path("palette").asText()).isEqualTo(tone);
            assertThat(EffectiveColorContext.current().constraints()).singleElement().satisfies(c->{
                assertThat(c.value()).isEqualTo(tone);assertThat(c.requirement()).isEqualTo(com.example.ykdsummer.fashion.domain.ColorConstraint.Requirement.PREFERRED);
            });
        }
        verify(planner,times(repair?1:0)).proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),anyString());
    }

    @ParameterizedTest @ValueSource(strings={"CONFLICT","OR_GROUP"})
    void conflictingOrGroupedToneScalarsAreNotSilentlyCleared(String mode)throws Exception{
        var json=new ObjectMapper();var planner=mock(LlmToolRoutePlanner.class);
        var guide=new StorefrontVisualGuideService(mock(JdbcTemplate.class),json,planner,mock(StorefrontTurnStore.class),mock(FashionDatasetCandidateService.class),
            mock(FashionExternalSelectionStore.class),mock(FashionRecommendationPreferences.class),mock(VisualMemoryPolicyStore.class),mock(StoreWeatherPolicy.class),
            mock(StorefrontCandidateFeedbackService.class),mock(FashionSearchContextStore.class));
        var decision=json.readTree("""
            {"action":"PHOTO_CONTINUE","query":{"category":"JEANS","palette":"%s"},"colors":[
             {"category":"JEANS","value":"DARK","operation":"INCLUDE","strength":"HARD","matchScope":"TONE","coverage":"PRIMARY",
              "lifetime":"TARGET","evidence":"深色","requirement":"PREFERRED","relatedPenalty":true,"interpretedAlternatives":[],"interpretationFamily":"","anyOfGroup":"%s"}]}
            """.formatted(mode.equals("CONFLICT")?"LIGHT":"DARK",mode.equals("OR_GROUP")?"choice":""));
        try(var colors=EffectiveColorContext.open(EffectiveColorPolicy.empty())){
            assertThat(guide.validateColorDecisionWithRecovery(new StorefrontTurnStore.Operation("journey","request","MESSAGE","{}","user"),decision,null,"深色的牛仔裤","{}")).isNull();
            assertThat(EffectiveColorContext.current().constraints()).isEmpty();
        }
        verifyNoInteractions(planner);
    }

    @ParameterizedTest @ValueSource(strings={"REPAIRED","REJECTED_AGAIN","NO_BUDGET","NO_RESPONSE"})
    void missingBlueExclusionIsRepairedWithoutChangingPhotoOrQuery(String mode)throws Exception{
        var json=new ObjectMapper();var planner=mock(LlmToolRoutePlanner.class);
        var guide=new StorefrontVisualGuideService(mock(JdbcTemplate.class),json,planner,mock(StorefrontTurnStore.class),mock(FashionDatasetCandidateService.class),
            mock(FashionExternalSelectionStore.class),mock(FashionRecommendationPreferences.class),mock(VisualMemoryPolicyStore.class),mock(StoreWeatherPolicy.class),
            mock(StorefrontCandidateFeedbackService.class),mock(FashionSearchContextStore.class));
        var original=json.readTree("""
            {"action":"PHOTO_CONTINUE","searchScope":"COMPANION","colors":[],"query":{"category":"PANTS","excluded":{"COLOR":["BLUE"]}},
            "anchorReferenceId":"owned-top","anchorPhotoId":"original-photo","anchorGarmentId":"top-1","excludedSource":"CURRENT_MESSAGE","negativeEvidence":"除蓝色之外的裤子"}
            """);
        var repaired=original.deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)repaired).put("anchorReferenceId","wrong-pants");
        ((com.fasterxml.jackson.databind.node.ObjectNode)repaired.path("query")).put("category","TOP");
        if(!mode.equals("REJECTED_AGAIN"))((com.fasterxml.jackson.databind.node.ArrayNode)repaired.path("colors")).add(json.readTree("""
            {"category":"PANTS","value":"BLUE","operation":"EXCLUDE","strength":"HARD","matchScope":"FAMILY","coverage":"SIGNIFICANT_COLORS",
             "lifetime":"TARGET","evidence":"除蓝色之外的裤子","requirement":"REQUIRED","relatedPenalty":true,"interpretedAlternatives":[],"interpretationFamily":"","anyOfGroup":""}
            """));
        when(planner.proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),anyString())).thenReturn(mode.equals("NO_RESPONSE")?Optional.empty():Optional.of(repaired));
        var budget=new AgentExecutionBudget(8,8);
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var quota=AgentExecutionBudgetHolder.open(budget);var colors=EffectiveColorContext.open(EffectiveColorPolicy.empty())){
            if(mode.equals("NO_BUDGET"))for(int i=0;i<3;i++)assertThat(budget.tryReserveCorrection("fixture","case"+i,"different"+i,false)).isTrue();
            var result=guide.validateColorDecisionWithRecovery(new StorefrontTurnStore.Operation("journey","request","MESSAGE","{}","user"),original,null,
                "用我自己的衣服搭配除蓝色之外的裤子","{}");
            if(mode.equals("REPAIRED")){
                assertThat(result.path("anchorReferenceId").asText()).isEqualTo("owned-top");
                assertThat(result.path("anchorPhotoId")).isEqualTo(original.path("anchorPhotoId"));
                assertThat(result.path("query")).isEqualTo(original.path("query"));
                assertThat(result.path("colors").get(0).path("operation").asText()).isEqualTo("EXCLUDE");
                assertThat(EffectiveColorContext.current().constraints()).anyMatch(c->c.value().equals("BLUE")&&c.category().equals("PANTS"));
            }else assertThat(result).isNull();
        }
        verify(planner,times(mode.equals("NO_BUDGET")?0:1)).proposeGuideJson(eq(JsonOutputContract.GUIDE_ACTION),anyString(),anyString());
    }
}
