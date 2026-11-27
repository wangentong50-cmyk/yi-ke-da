package com.example.ykdsummer.ai.orchestration;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AgentPlanningContractsTest {
    final ObjectMapper json=new ObjectMapper();
    @Test void contextHashIsCanonicalAndFactsAreDeeplyImmutable() {
        var source=new LinkedHashMap<String,Object>();source.put("b",List.of(Map.of("color","WHITE")));source.put("a",2);
        var a=AgentContextEnvelope.of("alice","journey",source,json);
        var b=AgentContextEnvelope.of("alice","journey",Map.of("a",2,"b",List.of(Map.of("color","WHITE"))),json);
        assertEquals(a.factVersion(),b.factVersion());source.put("a",3);assertEquals(2,a.facts().get("a"));
        assertThrows(UnsupportedOperationException.class,()->a.facts().put("a",3));
        assertThrows(UnsupportedOperationException.class,()->((List<?>)a.facts().get("b")).clear());
        assertNotEquals(a.factVersion(),AgentContextEnvelope.of("alice","journey",source,json).factVersion());
        assertThrows(IllegalArgumentException.class,()->AgentContextEnvelope.of("","journey",source,json));
    }
    @Test void graphRejectsUnregisteredActionsCyclesAndMissingDependencies() {
        var allowed=Set.of("READ");
        assertThrows(IllegalArgumentException.class,()->AgentPlanGraph.validate(List.of(new AgentPlanGraph.Step("a","DELETE",List.of(),"v1")),allowed));
        assertThrows(IllegalArgumentException.class,()->AgentPlanGraph.validate(List.of(new AgentPlanGraph.Step("a","READ",List.of("b"),"v1"),new AgentPlanGraph.Step("b","READ",List.of("a"),"v1")),allowed));
        assertThrows(IllegalArgumentException.class,()->AgentPlanGraph.validate(List.of(new AgentPlanGraph.Step("a","READ",List.of("missing"),"v1")),allowed));
    }
    @Test void changedBranchInvalidatesDescendantsButRetainsIndependentPreparation() {
        var old=List.of(step("cutout","photo-v1"),step("retrieve","q1"),new AgentPlanGraph.Step("select","READ",List.of("retrieve"),"c1"),new AgentPlanGraph.Step("board","READ",List.of("select","cutout"),"v1"));
        var next=List.of(step("cutout","photo-v1"),step("retrieve","q2"),new AgentPlanGraph.Step("select","READ",List.of("retrieve"),"c1"),new AgentPlanGraph.Step("board","READ",List.of("select","cutout"),"v1"));
        assertEquals(Set.of("cutout"),AgentPlanGraph.reusable(old,next,Set.of("cutout","retrieve","select","board")));
        assertEquals(List.of("retrieve"),AgentPlanGraph.ready(next,Set.of("cutout")).stream().map(AgentPlanGraph.Step::id).toList());
    }
    private AgentPlanGraph.Step step(String id,String key){return new AgentPlanGraph.Step(id,"READ",List.of(),key);}
    @Test void unknownExternalOutcomeNeverPermitsAutomaticGenerationRetry() {
        assertEquals(List.of(AgentRecoveryHint.Action.LOOKUP_RECEIPT),AgentRecoveryHint.forCode(AgentRecoveryHint.Code.RESULT_UNKNOWN,0).allowedActions());
        assertTrue(AgentRecoveryHint.forCode(AgentRecoveryHint.Code.RECEIPT_FAILED,0).requiresUserInput());
        assertEquals(List.of(AgentRecoveryHint.Action.STOP),AgentRecoveryHint.forCode(AgentRecoveryHint.Code.READ_TIMEOUT,2).allowedActions());
        for(var code:AgentRecoveryHint.Code.values())assertTrue(AgentRecoveryHint.forCode(code,0).remainingAttempts()<=2);
    }
    @Test void durableReservationFailureDoesNotConsumeLocalCapacityOrCallProvider() {
        var budget=new AgentExecutionBudget(2,2).onReservation(kind->false);
        assertFalse(budget.tryReserveModelRequest());assertEquals(0,budget.modelRequestsUsed());
        budget.onReservation(kind->true);assertTrue(budget.tryReserveModelRequest());assertEquals(1,budget.modelRequestsUsed());
    }
}
