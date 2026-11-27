package com.example.ykdsummer.storefront;

import com.example.ykdsummer.testsupport.IsolatedMySqlTestDatabase;
import com.example.ykdsummer.ai.orchestration.AgentPlanStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.localchat.*;
import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="PERSISTENCE_INTEGRATION",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StorefrontCompletedImageRecoveryDatabaseTest {
    IsolatedMySqlTestDatabase db;JdbcTemplate jdbc;AgentPlanStore plans;LocalChatEventStore events;
    StorefrontCompletedImageRecovery recovery;LocalImageAssetStore assets;String journey,user,task;LocalImageAssetStore.StoredImage output;
    @TempDir Path directory;
    @BeforeAll void open(){
        db=IsolatedMySqlTestDatabase.openFromEnvironment();jdbc=new JdbcTemplate(db.dataSource());
        jdbc.update("INSERT INTO storefront_stores(id,store_code,display_name,created_at,updated_at) VALUES(1,'test','test',NOW(),NOW())");
        jdbc.update("INSERT INTO storefront_devices(id,store_id,device_code,display_name,activation_token_hash,created_at,updated_at) VALUES(?,1,'test','test',?,NOW(),NOW())",UUID.randomUUID().toString(),"d".repeat(64));
    }
    @AfterAll void close(){if(db!=null)db.close();}
    @BeforeEach void setup(){
        for(String table:List.of("agent_plan_receipts","agent_plan_operations","agent_plan_revisions","agent_plan_steps","agent_plans","local_chat_events","async_tasks","storefront_journeys"))jdbc.update("DELETE FROM "+table);
        journey=UUID.randomUUID().toString();user="storefront:guest:"+journey;task="fixture-task";
        String device=jdbc.queryForObject("SELECT id FROM storefront_devices LIMIT 1",String.class);
        jdbc.update("""
            INSERT INTO storefront_journeys(id,store_id,device_id,principal_type,visitor_id,conversation_id,scoped_user_id,started_at,last_activity_at,expires_at)
            VALUES(?,1,?,'GUEST',?,?,?,TIMESTAMPADD(MINUTE,-1,NOW()),NOW(),TIMESTAMPADD(HOUR,1,NOW()))
            """,journey,device,UUID.randomUUID().toString(),UUID.randomUUID().toString(),user);
        plans=new AgentPlanStore(jdbc,new TransactionTemplate(new DataSourceTransactionManager(db.dataSource())),new ObjectMapper());
        events=new LocalChatEventStore(new JdbcLocalChatEventRepository(jdbc));assets=new LocalImageAssetStore(directory);
        var guard=new StorefrontAsyncResultGuard(jdbc);guard.setPlans(plans);recovery=new StorefrontCompletedImageRecovery(jdbc,plans,guard,assets,events);
        plans.accept(journey,user,"r1","COMPANION_SEARCH",Map.of("query","top"),false);
        jdbc.update("INSERT INTO async_tasks(task_id,external_user_id,task_type,status,started_at,retry_prompt) VALUES(?,?,'REVISION','RUNNING',NOW(),'fixture')",task,user);
        try(var scope=RecommendationPreferenceContext.open(user,journey,"r1")){plans.taskStarted(user,task,"REVISION","person",1);}
        output=assets.saveIncoming(user,"verified fixture",Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+c7xkAAAAASUVORK5CYII="),"image/png");
    }
    void complete(){plans.taskFinished(user,task,"SUCCEEDED",output.assetId(),output.version());jdbc.update("UPDATE async_tasks SET status='SUCCEEDED',result_asset_id=?,result_version=? WHERE task_id=?",output.assetId(),output.version(),task);}
    @Test void priorRevisionRecoversOnceAndDoesNotCompleteCurrentPlan(){
        plans.accept(journey,user,"r2","COMPANION_SEARCH",Map.of("query","pants"),false);complete();var current=plans.current(journey,user).orElseThrow();
        recovery.reconcile();recovery.reconcile();var delivered=events.after(user,0);assertThat(delivered).hasSize(1);
        assertThat(delivered.getFirst().text()).contains("此前","当时");assertThat(delivered.getFirst().assetId()).isEqualTo(output.assetId());
        assertThat(plans.current(journey,user).orElseThrow()).isEqualTo(current);assertThat(events.after("storefront:other",0)).isEmpty();
    }
    @Test void twoCompletedTasksAreDeliveredOnceEachEvenWhenOneBelongsToAnOlderPlan(){
        complete();
        plans.accept(journey,user,"r2","COMPANION_SEARCH",Map.of("query","pants"),false);
        String secondTask="second-fixture-task";
        jdbc.update("INSERT INTO async_tasks(task_id,external_user_id,task_type,status,started_at,retry_prompt) VALUES(?,?,'REVISION','RUNNING',NOW(),'fixture')",secondTask,user);
        try(var scope=RecommendationPreferenceContext.open(user,journey,"r2")){plans.taskStarted(user,secondTask,"REVISION","person",1);}
        var second=assets.saveGenerated(user,"second verified fixture",new byte[]{1,2,3},null);
        plans.taskFinished(user,secondTask,"SUCCEEDED",second.assetId(),second.version());
        jdbc.update("UPDATE async_tasks SET status='SUCCEEDED',result_asset_id=?,result_version=? WHERE task_id=?",second.assetId(),second.version(),secondTask);
        recovery.reconcile();recovery.reconcile();
        var delivered=events.after(user,0);assertThat(delivered).hasSize(2);
        assertThat(delivered).extracting(e->e.assetId()).containsExactlyInAnyOrder(output.assetId(),second.assetId());
        assertThat(delivered).anyMatch(e->e.text().contains("此前"));
        assertThat(events.after("storefront:other",0)).isEmpty();
    }
    @Test void currentReceiptRecoversAfterLostListenerAndRestart(){complete();recovery.reconcile();assertThat(events.after(user,0)).hasSize(1);assertThat(events.after(user,0).getFirst().text()).contains("恢复");}
    @Test void endedJourneyIsNotRecovered(){complete();jdbc.update("UPDATE storefront_journeys SET ended_at=NOW() WHERE id=?",journey);recovery.reconcile();assertThat(events.after(user,0)).isEmpty();}
    @Test void cancelledPlanIsNotRecovered(){complete();jdbc.update("UPDATE agent_plans SET status='CANCELLED' WHERE journey_id=?",journey);recovery.reconcile();assertThat(events.after(user,0)).isEmpty();}
    @Test void failedAndUnfinishedTasksAreNotPresentedAsSuccessful(){plans.taskFinished(user,task,"FAILED","",0);recovery.reconcile();assertThat(events.after(user,0)).isEmpty();}
    @Test void missingOrForeignImageIsNeverDelivered(){plans.taskFinished(user,task,"SUCCEEDED","missing-image",1);recovery.reconcile();assertThat(events.after(user,0)).isEmpty();}
}
