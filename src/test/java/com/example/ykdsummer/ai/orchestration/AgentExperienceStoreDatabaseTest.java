package com.example.ykdsummer.ai.orchestration;

import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentExperienceStoreDatabaseTest {
    AgentPlanStoreDatabaseTest env;AgentExperienceStore store;
    @BeforeEach void setup() throws Exception {env=new AgentPlanStoreDatabaseTest();env.setup();store=new AgentExperienceStore(env.jdbc,env.json,env.tx);}
    @AfterEach void close(){env.close();}
    String draft(String prefix) {
        for(int i=0;i<20;i++)store.record(prefix+i,1,"IMAGE_TASK",AgentRecoveryHint.Code.RESULT_UNKNOWN,2,1);
        return String.valueOf(store.reviewQueue().stream().filter(p->"DRAFT".equals(p.get("state"))).findFirst().orElseThrow().get("policy_id"));
    }
    com.fasterxml.jackson.databind.node.ArrayNode replay(String policy) {
        var cases=env.jdbc.queryForObject("SELECT evidence_case_ids_json FROM agent_experience_policies WHERE policy_id=?",String.class,policy);
        var result=env.json.createArrayNode();
        try{for(var id:env.json.readTree(cases))result.addObject().put("caseId",id.asText()).put("observedAction","LOOKUP_RECEIPT").put("expectedAction","LOOKUP_RECEIPT").put("duplicateEffects",0).put("scopeCorrect",true);}
        catch(Exception failure){throw new RuntimeException(failure);}return result;
    }
    AgentExperienceStore.Evaluation evaluation(com.fasterxml.jackson.databind.JsonNode replay,boolean human) {
        return new AgentExperienceStore.Evaluation(replay.size(),replay.size(),0,0,store.replayHash(replay),human,"independent-reviewer");
    }
    @Test void draftHasNoEffectAndPublishRequiresFrozenOwnedCasesAndHumanReview() {
        String id=draft("case");var replay=replay(id);
        assertTrue(store.active("IMAGE_TASK",AgentRecoveryHint.Code.RESULT_UNKNOWN).isEmpty());
        assertThrows(IllegalStateException.class,()->store.activate(id,1));
        assertThrows(IllegalArgumentException.class,()->store.validate(id,1,evaluation(replay,false),replay));
        var original=replay.get(0).path("caseId").asText();((com.fasterxml.jackson.databind.node.ObjectNode)replay.get(0)).put("caseId","foreign-case");
        assertThrows(IllegalArgumentException.class,()->store.validate(id,1,evaluation(replay,true),replay));
        ((com.fasterxml.jackson.databind.node.ObjectNode)replay.get(0)).put("caseId",original);
        store.validate(id,1,evaluation(replay,true),replay);store.activate(id,1);
        assertEquals(List.of("LOOKUP_RECEIPT"),store.active("IMAGE_TASK",AgentRecoveryHint.Code.RESULT_UNKNOWN).get("allowedActions"));
        assertTrue(store.active("COMPANION_SEARCH",AgentRecoveryHint.Code.RESULT_UNKNOWN).isEmpty());
    }
    @Test void evidenceHashAndTotalsCannotBeForgedAndPermissionsCannotExpand() {
        String id=draft("case");var replay=replay(id);var e=evaluation(replay,true);
        ((com.fasterxml.jackson.databind.node.ObjectNode)replay.get(0)).put("duplicateEffects",1);
        assertThrows(IllegalArgumentException.class,()->store.validate(id,1,e,replay));
        ((com.fasterxml.jackson.databind.node.ObjectNode)replay.get(0)).put("duplicateEffects",0).put("observedAction","RETRY_READ");
        assertThrows(IllegalArgumentException.class,()->store.validate(id,1,evaluation(replay,true),replay));
        ((com.fasterxml.jackson.databind.node.ObjectNode)replay.get(0)).put("observedAction","LOOKUP_RECEIPT");
        store.validate(id,1,evaluation(replay,true),replay);
        env.jdbc.update("UPDATE agent_experience_policies SET actions_json='[\"RETRY_READ\"]' WHERE policy_id=?",id);
        assertThrows(IllegalArgumentException.class,()->store.activate(id,1));
    }
    @Test void versionsCanBeRetiredAndRolledBackWithoutChangingCustomerTaste() {
        String v1=draft("a");var first=replay(v1);store.validate(v1,1,evaluation(first,true),first);store.activate(v1,1);
        String v2=draft("b");var second=replay(v2);store.validate(v2,2,evaluation(second,true),second);store.activate(v2,2);
        assertEquals(v2,store.active("IMAGE_TASK",AgentRecoveryHint.Code.RESULT_UNKNOWN).get("policyId"));
        store.activate(v1,1);assertEquals(v1,store.active("IMAGE_TASK",AgentRecoveryHint.Code.RESULT_UNKNOWN).get("policyId"));
        store.retire(v1,1);assertTrue(store.active("IMAGE_TASK",AgentRecoveryHint.Code.RESULT_UNKNOWN).isEmpty());
    }
}
