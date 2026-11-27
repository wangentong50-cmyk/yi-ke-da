package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StorefrontGarmentTaskStoreTest {
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    final StorefrontGarmentTaskStore store=new StorefrontGarmentTaskStore(jdbc,json,mock(ObjectProvider.class));
    GarmentTaskContract task(){return new GarmentTaskContract("task",2,"user","journey","request",List.of(new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,"blue-top","蓝上衣","TOP","POLO","LIGHT_BLUE","public","blue",1)),new LlmToolRoutePlanner.Constraints("PANTS",Set.of(),Set.of(),List.of(),List.of(new FashionGarmentRequirement("BOTTOM","PANTS","裤子",List.of()))));}
    @Test void taskSurvivesJsonRoundTripWithoutChangingOriginalIdentity()throws Exception{
        var copy=json.readValue(json.writeValueAsString(task()),GarmentTaskContract.class);assertThat(copy).isEqualTo(task());
        assertThat(json.readValue("{\"category\":\"PANTS\",\"hard\":[],\"soft\":[],\"colors\":[],\"garments\":[]}",LlmToolRoutePlanner.Constraints.class).preserved()).isEmpty();
    }
    @Test void candidatePageIdFitsExistingDatabaseColumnEvenForLongRequestIds(){
        try(var owner=RecommendationPreferenceContext.open("user","journey","long-request-".repeat(10));var scope=GarmentTaskContext.open()){
            GarmentTaskContext.bind(task());String id=StorefrontGarmentTaskStore.recommendationId();assertThat(id).startsWith("gt:").hasSizeLessThanOrEqualTo(36);
        }
    }
    @Test void missingLeaseCannotWriteTaskOrState(){
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var scope=GarmentTaskContext.open()){
            assertThatThrownBy(()->store.save(task())).hasMessageContaining("租约");verifyNoInteractions(jdbc);
        }
    }
    @Test void expiredOrStolenLeaseCannotUpdateTheActiveTask(){
        when(jdbc.update(anyString(),any(Object[].class))).thenReturn(0);
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var scope=GarmentTaskContext.open("worker",3)){
            assertThatThrownBy(()->store.save(task())).hasMessageContaining("租约已变化");
            verify(jdbc,times(1)).update(contains("r.lease_owner=? AND r.attempt_count=?"),any(Object[].class));
            verify(jdbc,never()).update(contains("INSERT INTO fashion_visual_guide_state"),any(Object[].class));
        }
    }
    @Test void internalTaskDoesNotLeakThroughOperationProgress()throws Exception{
        var raw=json.readTree("{\"stage\":\"SEARCH\",\"notice\":\"正在选款\",\"internalGarmentTask\":{\"user\":\"private-user\",\"preserved\":[]}}");
        var visible=StorefrontTurnStore.publicProgress(raw);assertThat(visible.path("stage").asText()).isEqualTo("SEARCH");assertThat(visible.has("internalGarmentTask")).isFalse();assertThat(raw.has("internalGarmentTask")).isTrue();
    }
    @Test void persistenceUsesInternalMetadataAndKeepsTheHashedPayloadImmutable(){
        when(jdbc.update(anyString(),any(Object[].class))).thenReturn(1);
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var scope=GarmentTaskContext.open("worker",3)){
            store.save(task());var calls=org.mockito.Mockito.mockingDetails(jdbc).getInvocations();
            assertThat(calls).allSatisfy(c->assertThat(c.getArgument(0).toString()).doesNotContain("SET payload_json","request_hash="));
            verify(jdbc).update(contains("internalGarmentTask"),any(Object[].class));verify(jdbc).update(contains("$.garmentTask"),any(Object[].class));
        }
    }
    @Test void aNewIndependentSearchClearsOnlyTheActivePointerAndKeepsHistoricalRequests(){
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var scope=GarmentTaskContext.open("worker",3)){
            GarmentTaskContext.offer(task());store.clearActive();assertThat(GarmentTaskContext.available()).isNull();
            verify(jdbc).update(contains("JSON_REMOVE(s.state_json,'$.garmentTask')"),any(Object[].class));
            assertThat(org.mockito.Mockito.mockingDetails(jdbc).getInvocations()).allSatisfy(call->assertThat(call.getArgument(0).toString()).doesNotContain("DELETE FROM","SET payload_json"));
        }
    }
    @Test void switchingFromSearchingPantsToKeepingPantsForcesNewTargetEvenIfReviewerSaysRefine(){
        when(jdbc.query(contains("$.query.category"),any(org.springframework.jdbc.core.RowMapper.class),any(),any())).thenReturn(List.of("PANTS"));
        var c=new LlmToolRoutePlanner.Constraints("TOP",Set.of(),Set.of(),List.of(),List.of(new FashionGarmentRequirement("TOP","TOP","",List.of())),List.of(new FashionPreservedGarment("BOTTOM","QUOTED","quoted:1","")));
        var plan=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of("search_quoted_companions"),"","COMPANION_SEARCH","SEARCH_EXTERNAL_CANDIDATES",Set.of(),List.of(),"EXTERNAL_CANDIDATE","TOP",c,List.of(),false,1);
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var scope=GarmentTaskContext.open()){
            GarmentTaskContext.offer(task());var checked=store.enforceTarget(plan,new FashionSearchPlanVerifier.Verification("REFINE",Set.of("colors"),Set.of("colors")));assertThat(checked.newTarget()).isTrue();
        }
    }
}
