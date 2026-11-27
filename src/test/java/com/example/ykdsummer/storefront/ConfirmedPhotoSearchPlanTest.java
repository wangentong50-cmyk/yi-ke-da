package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConfirmedPhotoSearchPlanTest {
    @ParameterizedTest @ValueSource(ints={0,3})
    void confirmedNextBatchKeepsItsOperationInsteadOfBecomingAnOrdinarySearch(int count){
        try(var owner=RecommendationPreferenceContext.open("user","journey","next-request")){
            var ref=new LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT","own-pants","original-photo",1);
            var source=ConfirmedPhotoSearchPlan.capture("user","previous-request","{\"category\":\"TOP\",\"outfitCount\":"+count+"}",ref,"TOP","MORE_OPTIONS");
            assertThat(source.plan().action()).isEqualTo("MORE_OPTIONS");
            assertThat(source.plan().references()).containsExactly(ref);
            assertThat(source.plan().selectedTools()).containsExactly(count==0?"search_temporary_garment_candidates":"search_quoted_companions");
            assertThat(source.plan().generateImage()).isFalse();
            assertThatThrownBy(()->ConfirmedPhotoSearchPlan.capture("user","previous-request","{\"category\":\"TOP\"}",ref,"TOP","TRY_ON")).hasMessageContaining("动作无效");
        }
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(ints={1,3,6})
    void explicitOutfitCountUsesTheExistingFixedSourceOutfitTool(int count)throws Exception{
        try(var owner=RecommendationPreferenceContext.open("user","journey","request")){
            var source=ConfirmedPhotoSearchPlan.capture("user","original","{\"category\":\"BOTTOM\",\"outfitCount\":"+count+"}",new LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT","own-top","photo",1),"BOTTOM");
            try(var photo=ConfirmedPhotoMatchContext.open("user",top(),"BOTTOM",source)){
                assertThat(source.plan().selectedTools()).containsExactly("search_quoted_companions");
                assertThat(source.plan().source()).isEqualTo("EXTERNAL_CANDIDATE");
                assertThat(ConfirmedPhotoMatchContext.permittedTools()).containsExactly("search_quoted_companions");
                var callback=mock(org.springframework.ai.tool.ToolCallback.class);
                when(callback.getToolDefinition()).thenReturn(org.springframework.ai.tool.definition.ToolDefinition.builder().name("search_quoted_companions").description("existing fixed-source search").inputSchema("{}").build());
                var compiler=new com.example.ykdsummer.ai.orchestration.AgentCapabilityCompiler();
                var state=new com.example.ykdsummer.ai.orchestration.AgentCapabilityCompiler.RequestState(true,false,false,false,false,false,false,false,false,false,Set.of());
                assertThat(compiler.candidates(List.of(callback),state)).containsExactly(callback);
                assertThat(compiler.compile(List.of(callback),source.plan(),state).rejectedTools()).isEmpty();
                assertThat(com.example.ykdsummer.ai.orchestration.AgentPlanCapabilityCoverage.check(source.plan(),Set.of("search_quoted_companions"),Set.of("search_quoted_companions"))).isEmpty();
                assertThat(source.plan().constraints().preserved()).singleElement().satisfies(p->{assertThat(p.origin()).isEqualTo("OWN_PHOTO");assertThat(p.id()).isEqualTo("own-top");assertThat(p.role()).isEqualTo("TOP");});
                assertThat(ConfirmedPhotoMatchContext.problem(source.plan())).isEmpty();
                assertThat(ConfirmedPhotoMatchContext.problem(source.plan().withReferences(List.of(new LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT","another","photo",1))))).isNotBlank();
            }
        }
    }
    final ObjectMapper json=new ObjectMapper();
    TemporaryGarmentReferenceStore.Reference top(){return new TemporaryGarmentReferenceStore.Reference("own-top","photo",1,"top","hash","black striped top","TOP","BLACK","STRIPED",new BigDecimal(".95"),Instant.now());}
    ColorConstraint color(String value,ColorConstraint.Operation op){return new ColorConstraint("BOTTOM",value,op,ColorConstraint.Strength.HARD,value.equals("DARK")?ColorConstraint.MatchScope.TONE:ColorConstraint.MatchScope.FAMILY,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,value.equals("DARK")?"深色系":"不要白色",op==ColorConstraint.Operation.EXCLUDE?ColorConstraint.Requirement.REQUIRED:ColorConstraint.Requirement.PREFERRED,true);}
    @ParameterizedTest @ValueSource(strings={"BOTTOM","PANTS","JEANS","TROUSERS","CARGO_PANTS"})
    void buttonKeepsOwnedPhotoAndEveryConfirmedColorAndLengthWithoutReplanning(String category)throws Exception {
        var q=json.readValue("{\"category\":\""+category+"\",\"shape\":{\"LENGTH\":\"FULL_LENGTH\"},\"excluded\":{\"COLOR\":[\"WHITE\"]},\"intent\":\"不要白色，深色系长裤\"}",StorefrontVisualGuideService.Query.class);
        var white=color("WHITE",ColorConstraint.Operation.EXCLUDE);var dark=color("DARK",ColorConstraint.Operation.INCLUDE);
        try(var owner=RecommendationPreferenceContext.open("user","journey","button");var colors=EffectiveColorContext.open(new EffectiveColorPolicy(List.of(white,dark)))) {
            var ref=new LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT","own-top","photo",1);
            var source=ConfirmedPhotoSearchPlan.capture("user","original-request",json.writeValueAsString(q),ref,"BOTTOM");
            try(var photo=ConfirmedPhotoMatchContext.open("user",top(),"BOTTOM",source);var evidence=SearchEvidenceContext.open(source)) {
                var plan=ConfirmedPhotoMatchContext.executablePlan();assertThat(plan.selectedTools()).containsExactly("search_temporary_garment_candidates");
                assertThat(plan.constraints().category()).isEqualTo(category);assertThat(plan.constraints().colors()).containsExactly(white,dark);
                assertThat(plan.constraints().garments().getFirst().predicates()).anySatisfy(p->{assertThat(p.attribute()).isEqualTo(FashionQueryPredicate.Attribute.LENGTH);assertThat(p.value()).isEqualTo("FULL_LENGTH");});
                plan.constraints().garments().getFirst().validateEvidence("button instruction",SearchEvidenceContext::category,SearchEvidenceContext::predicate);
                assertThat(PlannedColorPolicy.validate("button instruction",plan.constraints().colors()).constraints()).containsExactly(white,dark);
                assertThat(ConfirmedPhotoMatchContext.problem(plan)).isEmpty();
                var gateway=mock(SpringAiChatCompletionsGateway.class,CALLS_REAL_METHODS);var verifier=mock(FashionSearchPlanVerifier.class);var sheets=mock(StorefrontSearchSheetStore.class);
                ReflectionTestUtils.setField(gateway,"searchVerifier",verifier);ReflectionTestUtils.setField(gateway,"searchSheets",sheets);
                assertThat((String)ReflectionTestUtils.invokeMethod(gateway,"colorPlanProblem",plan,"button instruction")).isEmpty();
                verifyNoInteractions(verifier,sheets);
            }
        }
    }
    @Test void unrelatedColorPoliciesCannotLeakFromTheRetainedUpperGarment()throws Exception {
        var topColor=new ColorConstraint("TOP","BLACK",ColorConstraint.Operation.EXCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.FAMILY,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.JOURNEY,"上衣不要黑色");
        try(var owner=RecommendationPreferenceContext.open("user","journey","button");var colors=EffectiveColorContext.open(new EffectiveColorPolicy(List.of(topColor)))) {
            var source=ConfirmedPhotoSearchPlan.capture("user","original","{\"category\":\"BOTTOM\"}",new LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT","own-top","photo",1),"BOTTOM");
            assertThat(source.plan().constraints().colors()).isEmpty();
        }
    }
    @Test void missingTypedExclusionIsRejectedInsteadOfInvented(){
        try(var owner=RecommendationPreferenceContext.open("user","journey","button")) {
            assertThatThrownBy(()->ConfirmedPhotoSearchPlan.capture("user","original","{\"category\":\"BOTTOM\",\"excluded\":{\"COLOR\":[\"WHITE\"]}}",new LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT","own-top","photo",1),"BOTTOM")).hasMessageContaining("有效合同");
        }
    }
    @ParameterizedTest @ValueSource(strings={"OWNER","JOURNEY","VERSION","UNVERIFIED","EXPIRED"})
    void theConfirmedSheetCannotCrossOwnershipVersionOrApprovalBoundaries(String failure){
        try(var owner=RecommendationPreferenceContext.open("user","journey","button")) {
            var s=ConfirmedPhotoSearchPlan.capture("user","original","{\"category\":\"BOTTOM\"}",new LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT","own-top","photo",failure.equals("VERSION")?2:1),"BOTTOM");
            var bad=new SearchEvidenceContext.Source(failure.equals("OWNER")?"other":s.user(),failure.equals("JOURNEY")?"other":s.journey(),s.request(),s.evidenceText(),s.plan(),failure.equals("EXPIRED")?0:s.savedAt(),!failure.equals("UNVERIFIED"));
            assertThatThrownBy(()->ConfirmedPhotoMatchContext.open("user",top(),"BOTTOM",bad)).hasMessageContaining("不一致");
        }
    }
}
