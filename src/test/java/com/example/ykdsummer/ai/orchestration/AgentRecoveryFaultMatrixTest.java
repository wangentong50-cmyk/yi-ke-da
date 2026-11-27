package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** Frozen fault contracts. These simulate boundaries, not network availability or human quality. */
class AgentRecoveryFaultMatrixTest {
    AgentPlanStoreDatabaseTest e;
    @BeforeEach void setup() throws Exception{e=new AgentPlanStoreDatabaseTest();e.setup();}
    @AfterEach void close(){e.close();}
    void task(){try(var s=RecommendationPreferenceContext.open(e.owner,e.journey,"r1")){e.store.taskStarted(e.owner,"t","REVISION","person",1);}}
    @ParameterizedTest(name="{0}") @ValueSource(strings={"read-first-timeout","read-last-retry","read-budget-exhausted","submit-result-unknown","receipt-still-running","known-failed-receipt","wrong-owner","duplicate-success","contradictory-callback","changed-selection","changed-photo","explicit-cancel","new-goal","ended-journey","expired-plan","missing-receipt","missing-result-asset","atomic-publication","restart-unknown","retention-purge"})
    void faultDoesNotAuthorizeDuplicateSideEffectsOrStalePublication(String fault) {
        var callbacks=new AtomicInteger();
        switch(fault) {
            case "read-first-timeout" -> assertEquals(2,AgentRecoveryHint.forCode(AgentRecoveryHint.Code.READ_TIMEOUT,0).remainingAttempts());
            case "read-last-retry" -> assertEquals(1,AgentRecoveryHint.forCode(AgentRecoveryHint.Code.READ_TIMEOUT,1).remainingAttempts());
            case "read-budget-exhausted" -> assertEquals(List.of(AgentRecoveryHint.Action.STOP),AgentRecoveryHint.forCode(AgentRecoveryHint.Code.READ_TIMEOUT,2).allowedActions());
            case "submit-result-unknown" -> {task();e.store.taskFinished(e.owner,"t","UNKNOWN","",0);assertEquals(List.of(AgentRecoveryHint.Action.LOOKUP_RECEIPT),e.store.recovery(e.journey,e.owner).allowedActions());}
            case "receipt-still-running" -> {task();assertEquals(AgentRecoveryHint.Code.RECEIPT_RUNNING,e.store.recovery(e.journey,e.owner).code());}
            case "known-failed-receipt" -> {task();e.store.taskFinished(e.owner,"t","FAILED","",0);assertTrue(e.store.recovery(e.journey,e.owner).requiresUserInput());}
            case "wrong-owner" -> {task();assertFalse(e.store.publishIfCurrent("storefront:bob","t",callbacks::incrementAndGet));}
            case "duplicate-success" -> {task();e.store.taskFinished(e.owner,"t","SUCCEEDED","image",1);e.store.taskFinished(e.owner,"t","SUCCEEDED","different-image",2);assertEquals("image",e.jdbc.queryForObject("SELECT asset_id FROM agent_plan_receipts",String.class));}
            case "contradictory-callback" -> {task();e.store.taskFinished(e.owner,"t","SUCCEEDED","image",1);e.store.taskFinished(e.owner,"t","FAILED","",0);assertEquals("SUCCEEDED",e.jdbc.queryForObject("SELECT status FROM agent_plan_receipts",String.class));}
            case "changed-selection" -> {task();e.store.selected(e.journey,e.owner,"r2","new");assertFalse(e.store.publishIfCurrent(e.owner,"t",callbacks::incrementAndGet));}
            case "changed-photo" -> {task();var p=e.store.current(e.journey,e.owner).orElseThrow();e.store.revise(e.journey,e.owner,"r2",p.revision(),Map.of("sourceVersion",2));assertFalse(e.store.allowResult(e.owner,"t"));}
            case "explicit-cancel" -> {task();e.store.cancel(e.journey,e.owner,"r2");assertFalse(e.store.allowResult(e.owner,"t"));}
            case "new-goal" -> {task();var old=e.store.current(e.journey,e.owner).orElseThrow();e.store.accept(e.journey,e.owner,"r2","SEARCH",Map.of("query","new"),true);assertNotEquals(old.planId(),e.store.current(e.journey,e.owner).orElseThrow().planId());assertFalse(e.store.allowResult(e.owner,"t"));}
            case "ended-journey" -> {task();e.jdbc.update("UPDATE storefront_journeys SET ended_at=CURRENT_TIMESTAMP");assertFalse(e.store.allowResult(e.owner,"t"));}
            case "expired-plan" -> {task();e.jdbc.update("UPDATE agent_plans SET expires_at=TIMESTAMPADD(SECOND,-1,CURRENT_TIMESTAMP)");e.store.reconcile();assertFalse(e.store.allowResult(e.owner,"t"));}
            case "missing-receipt" -> {e.start();e.store.checkpoint(e.journey,e.owner,"r1","WORKFLOW","UNKNOWN",503);assertEquals(AgentRecoveryHint.Code.RESULT_UNKNOWN,e.store.recovery(e.journey,e.owner).code());}
            case "missing-result-asset" -> {task();assertThrows(IllegalArgumentException.class,()->e.store.taskFinished(e.owner,"t","SUCCEEDED","",0));}
            case "atomic-publication" -> {task();e.store.taskFinished(e.owner,"t","SUCCEEDED","image",1);assertThrows(IllegalStateException.class,()->e.store.publishIfCurrent(e.owner,"t",()->{throw new IllegalStateException("event storage unavailable");}));assertNotEquals("COMPLETED",e.store.current(e.journey,e.owner).orElseThrow().status());}
            case "restart-unknown" -> {task();e.jdbc.update("INSERT INTO async_tasks VALUES('t',?,'UNKNOWN','',0)",e.owner);e.store=new AgentPlanStore(e.jdbc,e.tx,e.json);e.store.reconcile();assertEquals(AgentRecoveryHint.Code.RESULT_UNKNOWN,e.store.recovery(e.journey,e.owner).code());}
            case "retention-purge" -> {task();e.store.purgeJourney(e.journey);assertTrue(e.store.context(e.journey,e.owner).isEmpty());assertEquals(0,e.jdbc.queryForObject("SELECT COUNT(*) FROM agent_plan_receipts",Integer.class));}
            default -> fail("Missing frozen fault");
        }
        assertEquals(0,callbacks.get(),"Rejected or failing paths cannot publish new effects");
    }
}
