package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.orchestration.AgentExpertContract.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.knowledge.StylingKnowledgeService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StylingRecommendationServiceTest {
    @Test void allowedNearColorSurvivesExpertReviewAndCannotBeRelabelledExact() {
        ready("PASS");
        var exact=item("a","BLUE").withColorMatch(com.example.ykdsummer.fashion.domain.FashionColorMatch.exact("BLUE","BLUE"));
        var near=item("b","CYAN").withColorMatch(new com.example.ykdsummer.fashion.domain.FashionColorMatch("APPROXIMATE","BLUE","CYAN",
            "PALETTE_REFERENCE",18d,"青色，与蓝色有差别",com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.VERSION));
        var result=service.rank("owner","op","EXTERNAL_CANDIDATE","BOTTOM","",json.valueToTree(Map.of("query",Map.of("color","BLUE"))),
            null,List.of(exact,near),List.of(exact,near),Set.of(),Set.of(),2);
        assertThat(result).containsExactly(exact,near);
        assertThat(result.get(1).colorMatch().mode()).isEqualTo("APPROXIMATE");
        var request=ArgumentCaptor.forClass(Request.class);verify(experts).evaluate(request.capture());
        assertThat(request.getValue().intent().constraints().path("allowedApproximateColors").get(0).path("candidateId").asText()).isEqualTo("b");
        assertThat((Map<?,?>)request.getValue().candidates().get(1).visualFacts().get("colorMatch")).extracting(m->m.get("mode")).isEqualTo("APPROXIMATE");
    }
    @Test void onlyConfidentStructuredPhotoFitMayEnableFitSpecificKnowledge() {
        var high=new com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore.Reference("r","asset",1,"g","hash","宽松蓝裤",
                "BOTTOM","BLUE","SOLID",new java.math.BigDecimal("0.95"),java.time.Instant.now(),"LOOSE",new java.math.BigDecimal("0.92"));
        var fact=AgentExpertEvidence.temporaryFact(high);
        var rule=new com.example.ykdsummer.fashion.knowledge.StylingKnowledgeCorpus.Applicability(true,List.of("BOTTOM"),List.of(),List.of("LOOSE"),List.of());
        assertThat(rule.rejection(new com.example.ykdsummer.fashion.knowledge.StylingKnowledgeCorpus.Context("BOTTOM",fact.visualFacts()))).isEmpty();
        var low=new com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore.Reference("r","asset",1,"g","hash","宽松蓝裤",
                "BOTTOM","BLUE","SOLID",new java.math.BigDecimal("0.95"),java.time.Instant.now(),"LOOSE",new java.math.BigDecimal("0.5"));
        assertThat(rule.rejection(new com.example.ykdsummer.fashion.knowledge.StylingKnowledgeCorpus.Context("BOTTOM",AgentExpertEvidence.temporaryFact(low).visualFacts())))
                .isEqualTo("ANCHOR_FIT_MISMATCH_OR_UNKNOWN");
    }
    final ObjectMapper json=new ObjectMapper();
    final StylingKnowledgeService knowledge=mock(StylingKnowledgeService.class);
    final AgentExpertCoordinator experts=spy(new AgentExpertCoordinator(mock(LlmToolRoutePlanner.class),json));
    final FashionDecisionEvidenceStore journal=mock(FashionDecisionEvidenceStore.class);
    final StylingRecommendationService service=new StylingRecommendationService(json,knowledge,experts,journal);
    final List<FashionExternalCandidate> pool=List.of(item("a"),item("b"));
    final Candidate anchor=new Candidate("temporary-id","person-photo",2,"verified-hash","TOP",
        Map.of("color","MULTICOLOR","pattern","STRIPED","description","黑白条纹上衣"));

    @Test void knowledgeExpansionKeepsOriginalQueryAndOnlyUsesVerifiedHints() {
        var evidence=new StylingKnowledgeService.Retrieval("RETRIEVED","public-kb","corpus-v2",List.of(),1);
        when(knowledge.retrieve(anyString(),eq("BOTTOM"),eq("COMMUTE"),any())).thenReturn(evidence);
        when(knowledge.retrievalHints(evidence)).thenReturn(List.of("比较常规轮廓下装"));
        var constraints=json.valueToTree(Map.of("query",Map.of("category","BOTTOM","description","找通勤裤子")));
        assertThat(service.supplementalProductQuery("搭配参考单品：黑白条纹上衣；用户检索要求：通勤裤子",
                "BOTTOM","COMMUTE",constraints,anchor))
            .contains("搭配参考单品：黑白条纹上衣","用户检索要求：通勤裤子","穿搭参考方向：比较常规轮廓下装");
        assertThat(service.supplementalProductQuery("原查询","BOTTOM","COMMUTE",constraints,null)).isBlank();
        verify(knowledge).retrieve(anyString(),eq("BOTTOM"),eq("COMMUTE"),any());
    }
    @Test void preRetrievalCanBeDisabledWithoutDisablingLaterKnowledgeRanking() {
        org.springframework.test.util.ReflectionTestUtils.setField(service,"preRetrievalEnabled",false);
        assertThat(service.supplementalProductQuery("原查询","BOTTOM","COMMUTE",
            json.valueToTree(Map.of("query",Map.of("category","BOTTOM"))),anchor)).isBlank();
        verifyNoInteractions(knowledge);
    }

    void ready(String status) {
        when(knowledge.retrieve(anyString(),anyString(),anyString(),any())).thenReturn(new StylingKnowledgeService.Retrieval(
            "RETRIEVED","public-kb","corpus-v2",List.of(new StylingKnowledgeService.Evidence(
                "R005","条纹单品搭配","S1","corpus-v2",.8,"比较低图案密度下装，用户要求优先。")),1));
        doReturn(new Result(List.of("b","a"),status,"hash","run",Mode.LLM_CHILDREN,List.of(Capability.STYLIST),List.of(),2,0))
            .when(experts).evaluate(any());
    }
    @Test void bothAnchorSourcesFreezeSameEvidenceAndRankRealPool() {
        ready("PASS");
        try(var scope=RecommendationPreferenceContext.open("owner","journey","op")) {
            for(String source:List.of("TEMPORARY_IMAGE","EXTERNAL_CANDIDATE")) {
                var result=rank(source,"BOTTOM","op");assertThat(result).extracting(FashionExternalCandidate::candidateCode).containsExactly("b");
            }
        }
        var calls=ArgumentCaptor.forClass(Request.class);verify(experts,times(2)).evaluate(calls.capture());
        for(var r:calls.getAllValues()) {
            assertThat(r.origin()).isEqualTo("STOREFRONT");assertThat(r.retained()).isEqualTo(anchor);
            assertThat(r.intent().constraints().path("knowledgeEvidence").get(0).path("ruleId").asText()).isEqualTo("R005");
            assertThat(r.intent().constraints().path("query").path("excludedColors").get(0).asText()).isEqualTo("BLACK");
        }
        var query=ArgumentCaptor.forClass(String.class);verify(knowledge,times(2)).retrieve(query.capture(),eq("BOTTOM"),eq("日常"),any());
        assertThat(query.getAllValues()).allSatisfy(q->assertThat(q).contains("黑白条纹上衣").doesNotContain("owner","journey","person-photo","temporary-id"));
    }
    @Test void expertFailureKeepsAuthoritativeFallbackAndSpecificSubtypeStillRetrievesParentRules() {
        ready("MODEL_UNAVAILABLE");assertThat(rank("TEMPORARY_IMAGE","TROUSERS","op")).isEqualTo(List.of(pool.getFirst()));
        verify(knowledge).retrieve(anyString(),eq("BOTTOM"),eq("日常"),any());
    }
    @Test void unboundRequestCannotAcquireStorefrontOrigin() {
        ready("PASS");rank("TEMPORARY_IMAGE","BOTTOM","op");
        var call=ArgumentCaptor.forClass(Request.class);verify(experts).evaluate(call.capture());assertThat(call.getValue().origin()).isEqualTo("GATEWAY");
    }
    @Test void mismatchedOperationCannotAcquireStorefrontOrigin() {
        ready("PASS");try(var scope=RecommendationPreferenceContext.open("owner","journey","other-op")) {
            rank("TEMPORARY_IMAGE","BOTTOM","op");
        }
        var call=ArgumentCaptor.forClass(Request.class);verify(experts).evaluate(call.capture());assertThat(call.getValue().origin()).isEqualTo("GATEWAY");
    }
    @Test void otherOwnerAndExcludedPoolAreRejectedBeforeAnyModelOrKnowledgeCall() {
        try(var scope=RecommendationPreferenceContext.open("other","journey","op")) {
            assertThatThrownBy(()->rank("TEMPORARY_IMAGE","BOTTOM","op")).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(()->service.rank("owner","op","TEMPORARY_IMAGE","BOTTOM","",json.createObjectNode(),anchor,
            pool,List.of(pool.getFirst()),Set.of("a"),Set.of(),1)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(knowledge,experts,journal);
    }
    List<FashionExternalCandidate> rank(String source,String target,String request) {
        return service.rank("owner",request,source,target,"日常",json.valueToTree(Map.of("query",Map.of("category",target,
            "excludedColors",List.of("BLACK")))),anchor,pool,List.of(pool.getFirst()),Set.of(),Set.of(),1);
    }
    static FashionExternalCandidate item(String id) {
        return item(id,"GRAY");
    }
    static FashionExternalCandidate item(String id,String color) {
        return new FashionExternalCandidate(id,"真实裤子","BOTTOM","TROUSERS","UNISEX",color,List.of(),List.of("CASUAL"),
            List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,"asset-"+id,1,"image/png","","hash-"+id);
    }
}
