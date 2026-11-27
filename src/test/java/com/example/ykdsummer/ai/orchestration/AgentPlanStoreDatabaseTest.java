package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

class AgentPlanStoreDatabaseTest {
    JdbcTemplate jdbc;TransactionTemplate tx;ObjectMapper json=new ObjectMapper();AgentPlanStore store;
    String journey=UUID.randomUUID().toString(),owner="storefront:alice";
    @BeforeEach void setup() throws Exception {
        var ds=new DriverManagerDataSource("jdbc:h2:mem:plan_"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        jdbc=new JdbcTemplate(ds);tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        jdbc.execute("CREATE TABLE storefront_journeys(id CHAR(36) PRIMARY KEY,scoped_user_id VARCHAR(255),ended_at TIMESTAMP,expires_at TIMESTAMP)");
        jdbc.execute("CREATE TABLE async_tasks(task_id VARCHAR(64),external_user_id VARCHAR(255),status VARCHAR(24),result_asset_id VARCHAR(64),result_version INT)");
        jdbc.execute("CREATE TABLE storefront_web_request(journey_id CHAR(36),request_id VARCHAR(64),request_kind VARCHAR(32),status VARCHAR(24),http_status INT)");
        try(var input=getClass().getResourceAsStream("/db/migration/V64__agent_plans_and_experience.sql")) {
            String sql=new String(input.readAllBytes(),StandardCharsets.UTF_8).replace(" JSON "," LONGTEXT ")
                .replaceAll("(?m)^\\s*(?:,?INDEX|,?UNIQUE KEY) [^\\r\\n]*\\r?\\n","")
                .replaceAll("ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci","")
                .replaceAll(",\\s*\\)\\s*;","\n);");
            for(String statement:sql.split(";"))if(!statement.isBlank())jdbc.execute(statement);
        }
        jdbc.update("INSERT INTO storefront_journeys VALUES(?,?,NULL,TIMESTAMPADD(HOUR,1,CURRENT_TIMESTAMP))",journey,owner);
        store=new AgentPlanStore(jdbc,tx,json);
    }
    @AfterEach void close(){if(jdbc!=null)jdbc.execute("SHUTDOWN");}
    Map<String,Object> goal(String query,int version){return Map.of("query",query,"anchorCandidateCode","my-top","anchorAssetVersion",version,"anchorContentHash","hash"+version,"batchRequest",query);}
    void start(){store.accept(journey,owner,"r1","COMPANION_SEARCH",goal("gray",1),false);}
    @Test void expiryDoesNotTouchLiveOrTerminalPlansAndRechecksAConcurrentRenewal() {
        start();String active=store.current(journey,owner).orElseThrow().planId();
        store.accept(journey,owner,"new","COMPANION_SEARCH",goal("blue",2),true);
        String renewed=store.current(journey,owner).orElseThrow().planId();
        jdbc.update("UPDATE agent_plans SET expires_at=TIMESTAMPADD(MINUTE,-1,CURRENT_TIMESTAMP),status='WAITING_USER' WHERE plan_id=?",active);
        store.expirePlans();
        assertEquals("EXPIRED",jdbc.queryForObject("SELECT status FROM agent_plans WHERE plan_id=?",String.class,active));
        assertEquals("VALIDATED",jdbc.queryForObject("SELECT status FROM agent_plans WHERE plan_id=?",String.class,renewed));
    }
    @Test void runningSubmissionSurvivesSelectionAndNewGoalButCannotMutateNewPlan() {
        start();var original=store.current(journey,owner).orElseThrow();
        try(var scope=RecommendationPreferenceContext.open(owner,journey,"r1")){store.taskStarted(owner,"old-task","REVISION","person",1);}
        store.accept(journey,owner,"r2","COMPANION_SEARCH",goal("blue",2),false);
        assertTrue(store.allowInFlightTask(owner,"old-task"));assertFalse(store.allowResult(owner,"old-task"));
        store.accept(journey,owner,"r3","COMPANION_SEARCH",goal("red",3),true);
        assertEquals("SUPERSEDED",jdbc.queryForObject("SELECT status FROM agent_plans WHERE plan_id=?",String.class,original.planId()));
        assertTrue(store.allowInFlightTask(owner,"old-task"));assertFalse(store.allowInFlightTask("storefront:bob","old-task"));
        var before=store.current(journey,owner).orElseThrow();
        store.taskFinished(owner,"old-task","SUCCEEDED","old-result",1);
        assertTrue(store.allowCompletedResult(owner,"old-task","old-result",1));assertEquals(before,store.current(journey,owner).orElseThrow());
        assertEquals("SUPERSEDED",jdbc.queryForObject("SELECT status FROM agent_plans WHERE plan_id=?",String.class,original.planId()));
    }
    @Test void explicitCancelAlsoBlocksOriginalTaskAfterItsPlanWasSuperseded() {
        start();try(var scope=RecommendationPreferenceContext.open(owner,journey,"r1")){store.taskStarted(owner,"old-task","REVISION","person",1);}
        store.accept(journey,owner,"r2","COMPANION_SEARCH",goal("blue",2),true);
        store.cancel(journey,owner,"cancel");assertFalse(store.allowInFlightTask(owner,"old-task"));
        store.taskFinished(owner,"old-task","SUCCEEDED","late-result",1);
        assertFalse(store.allowCompletedResult(owner,"old-task","late-result",1));
    }
    @Test void endedJourneyNeverAllowsRunningOldTask() {
        start();try(var scope=RecommendationPreferenceContext.open(owner,journey,"r1")){store.taskStarted(owner,"old-task","REVISION","person",1);}
        jdbc.update("UPDATE storefront_journeys SET ended_at=CURRENT_TIMESTAMP WHERE id=?",journey);
        assertFalse(store.allowInFlightTask(owner,"old-task"));
    }
    @Test void completedPriorRevisionCanBeDeliveredAsHistoryWithoutCompletingNewPlan() {
        start();try(var scope=RecommendationPreferenceContext.open(owner,journey,"r1")){store.taskStarted(owner,"earlier","REVISION","person",1);}
        store.accept(journey,owner,"r2","COMPANION_SEARCH",goal("blue",2),false);
        store.taskFinished(owner,"earlier","SUCCEEDED","approved-image",1);
        assertFalse(store.allowResult(owner,"earlier"));assertTrue(store.allowCompletedResult(owner,"earlier","approved-image",1));
        var current=new java.util.concurrent.atomic.AtomicInteger();var historical=new java.util.concurrent.atomic.AtomicInteger();
        var before=store.current(journey,owner).orElseThrow();
        assertTrue(store.publishCompletedIfOwned(owner,"earlier","approved-image",1,current::incrementAndGet,historical::incrementAndGet));
        assertEquals(0,current.get());assertEquals(1,historical.get());assertEquals(before,store.current(journey,owner).orElseThrow());
        assertFalse(store.allowCompletedResult("storefront:bob","earlier","approved-image",1));
        assertFalse(store.allowCompletedResult(owner,"earlier","wrong-image",1));
        assertFalse(store.allowCompletedResult(owner,"earlier","approved-image",2));
    }
    @Test void cancelledOrEndedJourneyNeverReceivesEarlierCompletedTask() {
        start();try(var scope=RecommendationPreferenceContext.open(owner,journey,"r1")){store.taskStarted(owner,"earlier","REVISION","person",1);}
        store.accept(journey,owner,"r2","COMPANION_SEARCH",goal("blue",2),false);store.taskFinished(owner,"earlier","SUCCEEDED","approved-image",1);
        jdbc.update("UPDATE storefront_journeys SET ended_at=CURRENT_TIMESTAMP WHERE id=?",journey);
        assertFalse(store.allowCompletedResult(owner,"earlier","approved-image",1));
        jdbc.update("UPDATE storefront_journeys SET ended_at=NULL WHERE id=?",journey);
        jdbc.update("UPDATE agent_plans SET status='CANCELLED' WHERE journey_id=?",journey);
        assertFalse(store.allowCompletedResult(owner,"earlier","approved-image",1));
    }
    String step(String id){return jdbc.queryForObject("SELECT status FROM agent_plan_steps WHERE plan_id=? AND revision=? AND step_id=?",String.class,store.current(journey,owner).orElseThrow().planId(),store.current(journey,owner).orElseThrow().revision(),id);}
    @Test void planIsDurableScopedAndRevisionChecked() {
        start();var p=store.current(journey,owner).orElseThrow();
        assertEquals(p,new AgentPlanStore(jdbc,tx,json).current(journey,owner).orElseThrow());
        assertTrue(store.current(journey,"storefront:bob").isEmpty());
        assertThrows(IllegalArgumentException.class,()->store.accept(journey,"storefront:bob","x","SEARCH",Map.of(),false));
        store.revise(journey,owner,"r2",1,Map.of("query","blue"));
        assertThrows(IllegalStateException.class,()->store.revise(journey,owner,"r3",1,Map.of("query","black")));
        assertEquals(2,store.current(journey,owner).orElseThrow().revision());
    }
    @Test void reselectReusesWhiteCutoutAndCopiesActualEvidenceWhileInvalidatingBoard() {
        start();store.completeStep(journey,owner,"r1","prepare-anchor",json.valueToTree(Map.of("sha","cutout-content")));
        store.completeStep(journey,owner,"r1","retrieve",json.valueToTree(List.of("c1","c2")));
        store.selected(journey,owner,"r2","c1");store.boardCommitted(journey,owner,"r2","TRY_ON_TEMPORARY_OUTFIT","board1");
        store.selected(journey,owner,"r3","c2");
        assertEquals("SUCCEEDED",step("prepare-anchor"));assertEquals("PENDING",step("compose"));
        assertTrue(store.export(journey,owner,false).contains("PREPARE_ANCHOR"));
        assertTrue(store.context(journey,owner).toString().contains("cutout-content"));
        store.revise(journey,owner,"photo2",store.current(journey,owner).orElseThrow().revision(),goal("gray",2));
        assertEquals("PENDING",step("prepare-anchor"));
    }
    @Test void durableBudgetCannotResetAcrossRestartOrRevisionsAndCostIsIdempotent() {
        start();for(int i=0;i<60;i++)assertTrue(store.reserve(journey,owner,"r1","MODEL"));
        store.recordCost(journey,owner,"r1",60,2);store.recordCost(journey,owner,"r1",60,2);
        store=new AgentPlanStore(jdbc,tx,json);store.revise(journey,owner,"r2",1,Map.of("query","blue"));
        for(int i=0;i<4;i++)assertTrue(store.reserve(journey,owner,"r2","MODEL"));
        assertFalse(store.reserve(journey,owner,"r2","MODEL"));
        assertEquals(64,store.current(journey,owner).orElseThrow().modelRequestsUsed());
        assertEquals(2,store.current(journey,owner).orElseThrow().toolRoundsUsed());
        assertEquals(AgentRecoveryHint.Code.BUDGET_EXHAUSTED,store.recovery(journey,owner).code());
    }
    @Test void receiptSurvivesRestartAndDuplicateCallbacksAndLateResultsCannotPublish() {
        start();try(var scope=RecommendationPreferenceContext.open(owner,journey,"r1")){store.taskStarted(owner,"t1","REVISION","person",1);store.taskStarted(owner,"t1","REVISION","person",1);}
        assertEquals(AgentRecoveryHint.Code.RECEIPT_RUNNING,store.recovery(journey,owner).code());
        assertFalse(store.allowResult("storefront:bob","t1"));
        store=new AgentPlanStore(jdbc,tx,json);store.selected(journey,owner,"r2","new-pants");
        store.taskFinished(owner,"t1","SUCCEEDED","old-image",1);store.taskFinished(owner,"t1","FAILED","",0);
        assertEquals("SUCCEEDED",jdbc.queryForObject("SELECT status FROM agent_plan_receipts WHERE task_id='t1'",String.class));
        assertFalse(store.allowResult(owner,"t1"));store.published(owner,"t1");
        assertNotEquals("COMPLETED",store.current(journey,owner).orElseThrow().status());
    }
    @Test void onlyDurablePublicationCompletesTheCurrentTask() {
        try(var scope=RecommendationPreferenceContext.open(owner,journey,"r1")){store.taskStarted(owner,"t1","REVISION","person",1);}
        store.taskFinished(owner,"t1","SUCCEEDED","image",1);
        assertEquals("WAITING_USER",store.current(journey,owner).orElseThrow().status());
        store.published(owner,"t1");assertEquals("COMPLETED",store.current(journey,owner).orElseThrow().status());
        store.published(owner,"t1");assertEquals("COMPLETED",store.current(journey,owner).orElseThrow().status());
    }
    @Test void receiptAndStepCompletionRollbackTogetherAndCanBeRetried() {
        try(var scope=RecommendationPreferenceContext.open(owner,journey,"r1")){store.taskStarted(owner,"atomic-task","REVISION","person",1);}
        var failing=new AgentPlanStore(jdbc,tx,json){
            @Override public void completeStep(String j,String u,String r,String step,com.fasterxml.jackson.databind.JsonNode refs){
                if("receipt".equals(step))throw new IllegalStateException("simulated step persistence failure");
                super.completeStep(j,u,r,step,refs);
            }
        };
        assertThrows(IllegalStateException.class,()->failing.taskFinished(owner,"atomic-task","SUCCEEDED","image",1));
        assertEquals("RUNNING",jdbc.queryForObject("SELECT status FROM agent_plan_receipts WHERE task_id='atomic-task'",String.class));
        assertEquals("WAITING_TASK",store.current(journey,owner).orElseThrow().status());
        store.taskFinished(owner,"atomic-task","SUCCEEDED","image",1);
        store.published(owner,"atomic-task");
        assertEquals("COMPLETED",store.current(journey,owner).orElseThrow().status());
    }
    @Test void concurrentStepAndPublicationUseTheSameParentLockOrder() throws Exception {
        try(var scope=RecommendationPreferenceContext.open(owner,journey,"r1")){store.taskStarted(owner,"parallel-task","REVISION","person",1);}
        store.taskFinished(owner,"parallel-task","SUCCEEDED","image",1);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var start=new java.util.concurrent.CountDownLatch(1);
            var receipt=pool.submit(()->{start.await();for(int i=0;i<20;i++)store.completeStep(journey,owner,"r1","receipt",json.valueToTree(Map.of("taskId","parallel-task")));return true;});
            var publication=pool.submit(()->{start.await();for(int i=0;i<20;i++)assertTrue(store.publishIfCurrent(owner,"parallel-task",()->{}));return true;});
            start.countDown();assertTrue(receipt.get(10,java.util.concurrent.TimeUnit.SECONDS));assertTrue(publication.get(10,java.util.concurrent.TimeUnit.SECONDS));
        }
        assertEquals("COMPLETED",store.current(journey,owner).orElseThrow().status());
    }
    @Test void staleWorkerCannotSubmitAfterARevisionAndCheckpointReplayIsIdempotent() {
        start();store.selected(journey,owner,"r2","new");
        try(var scope=RecommendationPreferenceContext.open(owner,journey,"r1")) {
            assertThrows(IllegalStateException.class,()->store.taskStarted(owner,"old-task","REVISION","person",1));
        }
        store.checkpoint(journey,owner,"r2","SELECT","COMPLETE",200);store.checkpoint(journey,owner,"r2","SELECT","COMPLETE",200);
        assertEquals(1,store.current(journey,owner).orElseThrow().iterationCount());
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM agent_plan_receipts",Integer.class));
    }
    @Test void reconcileUsesReceiptsWithoutAnyExternalSubmission() {
        try(var scope=RecommendationPreferenceContext.open(owner,journey,"r1")){store.taskStarted(owner,"t1","REVISION","person",1);}
        jdbc.update("INSERT INTO async_tasks VALUES('t1',?,'SUCCEEDED','image',1)",owner);
        store.reconcile();store.reconcile();assertEquals("SUCCEEDED",step("receipt"));
        jdbc.update("UPDATE storefront_journeys SET ended_at=CURRENT_TIMESTAMP WHERE id=?",journey);
        assertFalse(store.allowResult(owner,"t1"));assertTrue(store.context(journey,owner).isEmpty());
    }
    @Test void knownCompletedAssetCanRecoverBrowserDeliveryWithoutResubmission() {
        try(var scope=RecommendationPreferenceContext.open(owner,journey,"r1")){store.taskStarted(owner,"t1","REVISION","person",1);}
        store.taskFinished(owner,"t1","SUCCEEDED","image",1);
        var events=org.mockito.Mockito.mock(com.example.ykdsummer.localchat.LocalChatEventStore.class);store.setDeliveryEvents(events);
        store.reconcile();store.reconcile();
        org.mockito.Mockito.verify(events).completedImage(owner,"t1","image",1,"已恢复这次生成的结果图");
        org.mockito.Mockito.verifyNoMoreInteractions(events);
        assertEquals("COMPLETED",store.current(journey,owner).orElseThrow().status());
    }
    @Test void selectedBoardToTryOnKeepsItsGraphAndActualCompletedResults() {
        store.selected(journey,owner,"selection","c1");
        store.boardCommitted(journey,owner,"selection","TRY_ON_TEMPORARY_OUTFIT","exact-board");
        try(var scope=RecommendationPreferenceContext.open(owner,journey,"tryon")) {
            store.observe("ORCHESTRATION",json.valueToTree(Map.of("taskClass","ASYNC",
                    "action","TRY_ON_TEMPORARY_OUTFIT","targetSlot","UNSPECIFIED",
                    "references",List.of(Map.of("assetId","garment","version",1)))));
            store.taskStarted(owner,"t1","REVISION","person",1,"target");
        }
        assertEquals("SELECT_OUTFIT",store.current(journey,owner).orElseThrow().goalAction());
        assertEquals("SUCCEEDED",step("select"));assertEquals("SUCCEEDED",step("compose"));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM agent_plan_steps WHERE action='RETRIEVE'",Integer.class));
        store.taskFinished(owner,"t1","SUCCEEDED","image",1);store.published(owner,"t1");
        assertEquals("COMPLETED",store.current(journey,owner).orElseThrow().status());
    }
    @Test void aStandaloneAsyncRouteUsesMinimalGraphAndPublicationCannotHideMissingSteps() {
        try(var scope=RecommendationPreferenceContext.open(owner,journey,"async")) {
            store.observe("ORCHESTRATION",json.valueToTree(Map.of("taskClass","ASYNC","action","GENERATE_IMAGE")));
        }
        assertEquals("IMAGE_TASK",store.current(journey,owner).orElseThrow().goalAction());
        assertEquals(4,store.context(journey,owner).get("steps") instanceof List<?> steps?steps.size():0);
        store.accept(journey,owner,"new","COMPANION_SEARCH",goal("gray",1),true);
        try(var scope=RecommendationPreferenceContext.open(owner,journey,"new")){store.taskStarted(owner,"t1","REVISION","person",1);}
        store.taskFinished(owner,"t1","SUCCEEDED","image",1);store.published(owner,"t1");
        assertNotEquals("COMPLETED",store.current(journey,owner).orElseThrow().status());
        assertEquals("PENDING",step("retrieve"));assertEquals("PENDING",step("compose"));
    }
    @Test void latePreparedPixelsDoNotInvalidateRetrievalFromTheSameSourceVersion() {
        var reference=Map.of("type","TEMPORARY_GARMENT","id","my-pants","assetId","original","version",1);
        try(var scope=RecommendationPreferenceContext.open(owner,journey,"search")) {
            store.observe("ORCHESTRATION",json.valueToTree(Map.of("taskClass","COMPLEX",
                    "action","SEARCH_TEMPORARY_GARMENT","references",List.of(reference))));
            store.observe("RETRIEVAL",json.valueToTree(Map.of("selected",List.of("c1","c2"))));
        }
        store.selected(journey,owner,"selection","c1");
        try(var scope=RecommendationPreferenceContext.open(owner,journey,"selection")) {
            store.observe("CUTOUT_READY",json.valueToTree(Map.of("anchorCandidateCode","my-pants",
                    "anchorAssetVersion",1,"anchorContentHash","exact-source","outputSha256","white-pixels")));
        }
        assertEquals("SUCCEEDED",step("retrieve"));assertEquals("SUCCEEDED",step("select"));
        store.boardCommitted(journey,owner,"selection","TRY_ON_TEMPORARY_OUTFIT","board");
        try(var scope=RecommendationPreferenceContext.open(owner,journey,"tryon")) {
            store.observe("ORCHESTRATION",json.valueToTree(Map.of("taskClass","ASYNC",
                    "action","TRY_ON_TEMPORARY_OUTFIT","references",List.of(reference))));
            store.taskStarted(owner,"t1","REVISION","person",1,"target");
        }
        assertEquals("SUCCEEDED",step("retrieve"));assertEquals("SUCCEEDED",step("select"));assertEquals("SUCCEEDED",step("compose"));
        store.taskFinished(owner,"t1","SUCCEEDED","result",1);store.published(owner,"t1");
        assertEquals("COMPLETED",store.current(journey,owner).orElseThrow().status());
    }
    @ParameterizedTest @ValueSource(ints={1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30})
    void frozenMultiTurnRevisionsKeepExactAnchorAndExcludeOldTarget(int count) {
        start();store.completeStep(journey,owner,"r1","prepare-anchor",json.valueToTree(Map.of("sha","stable")));
        for(int i=0;i<count;i++)store.selected(journey,owner,"select"+i,"pants"+i);
        var p=store.current(journey,owner).orElseThrow();assertEquals(count+1,p.revision());
        assertEquals("my-top",p.goal().path("anchorCandidateCode").asText());assertEquals("pants"+(count-1),p.goal().path("selectedCandidate").asText());
        assertEquals("SUCCEEDED",step("prepare-anchor"));assertEquals("PENDING",step("compose"));
    }
    @Test void oldTryonCompletionBetweenBeginAndFirstModelCannotExhaustANewRequest(){
        start();var old=store.current(journey,owner).orElseThrow();
        jdbc.update("INSERT INTO storefront_web_request VALUES(?,?,'MESSAGE','RUNNING',NULL)",journey,"new-message");
        store.begin(journey,owner,"new-message");
        jdbc.update("UPDATE agent_plans SET status='COMPLETED' WHERE plan_id=?",old.planId());
        assertTrue(store.reserve(journey,owner,"new-message","MODEL"));
        assertEquals(0,store.current(journey,owner).orElseThrow().modelRequestsUsed());
        store.completeStep(journey,owner,"new-message","retrieve",json.valueToTree(List.of("new-candidate")));
        assertEquals("PENDING",step("retrieve"));
        store.checkpoint(journey,owner,"new-message","MESSAGE","COMPLETE",200);store.recordCost(journey,owner,"new-message",1,0);
        assertEquals("COMPLETED",store.current(journey,owner).orElseThrow().status());
        assertEquals(0,store.current(journey,owner).orElseThrow().modelRequestsUsed());
        assertFalse(store.reserve(journey,owner,"new-message","MODEL"));
    }
    @Test void acceptingTheNewGoalPromotesItsBindingAndAccountsForInterpretation(){
        start();var old=store.current(journey,owner).orElseThrow();
        jdbc.update("INSERT INTO storefront_web_request VALUES(?,?,'MESSAGE','RUNNING',NULL)",journey,"next");store.begin(journey,owner,"next");
        jdbc.update("UPDATE agent_plans SET status='COMPLETED' WHERE plan_id=?",old.planId());
        var budget=new AgentExecutionBudget(8,8);
        try(var scope=AgentExecutionBudgetHolder.open(budget)) {
            budget.onReservation(kind->store.reserve(journey,owner,"next",kind));assertTrue(budget.tryReserveModelRequest());
            store.accept(journey,owner,"next","COMPANION_SEARCH",goal("dark",1),false);
            assertEquals(1,store.current(journey,owner).orElseThrow().modelRequestsUsed());
            assertTrue(budget.tryReserveModelRequest());assertEquals(2,store.current(journey,owner).orElseThrow().modelRequestsUsed());
            store.begin(journey,owner,"next");assertEquals("RUNNING",jdbc.queryForObject("SELECT state FROM agent_plan_operations WHERE request_id='next'",String.class));
        }
    }
    @ParameterizedTest @ValueSource(strings={"COMPLETE","FAILED","QUEUED"})
    void provisionalHistoryCannotAuthorizeWorkAfterTheRequestStopsRunning(String status){
        start();jdbc.update("INSERT INTO storefront_web_request VALUES(?,?,'MESSAGE',?,200)",journey,"next",status);store.begin(journey,owner,"next");
        assertFalse(store.reserve(journey,owner,"next","MODEL"));assertFalse(store.reserve(journey,owner,"next","TOOL"));
    }
    @Test void aValidatedOldOperationCannotBeReopenedAsProvisionalAfterCompletion(){
        start();jdbc.update("INSERT INTO storefront_web_request VALUES(?,?,'MESSAGE','RUNNING',NULL)",journey,"r1");
        jdbc.update("UPDATE agent_plans SET status='COMPLETED' WHERE journey_id=?",journey);store.begin(journey,owner,"r1");
        assertFalse(store.reserve(journey,owner,"r1","MODEL"));assertFalse(store.reserve(journey,owner,"r1","TOOL"));
    }

    @Test void quotaReservationAndFinalCheckpointShareAConsistentLockOrder()throws Exception {
        start();var pool=java.util.concurrent.Executors.newFixedThreadPool(2);var ready=new java.util.concurrent.CountDownLatch(1);
        try {
            var quota=pool.submit(()->{try{ready.await();for(int i=0;i<64;i++)store.reserve(journey,owner,"r1","MODEL");}catch(InterruptedException e){throw new RuntimeException(e);}});
            var finish=pool.submit(()->{try{ready.await();store.checkpoint(journey,owner,"r1","MESSAGE","COMPLETE",200);store.recordCost(journey,owner,"r1",20,0);}catch(InterruptedException e){throw new RuntimeException(e);}});
            ready.countDown();quota.get(15,java.util.concurrent.TimeUnit.SECONDS);finish.get(15,java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(store.current(journey,owner).orElseThrow().modelRequestsUsed()<=64);
        }finally{pool.shutdownNow();}
    }

}
