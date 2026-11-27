package com.example.ykdsummer.storefront;

import com.example.ykdsummer.testsupport.IsolatedMySqlTestDatabase;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="PERSISTENCE_INTEGRATION",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StorefrontEventPlacementDatabaseTest {
    IsolatedMySqlTestDatabase db;
    JdbcTemplate jdbc;
    StorefrontTurnStore turns;
    String device;
    @BeforeAll void open() {
        db=IsolatedMySqlTestDatabase.openFromEnvironment(); jdbc=new JdbcTemplate(db.dataSource());
        turns=new StorefrontTurnStore(jdbc,new TransactionTemplate(new DataSourceTransactionManager(db.dataSource())),new ObjectMapper());
        jdbc.update("INSERT INTO storefront_stores(id,store_code,display_name,created_at,updated_at) VALUES(1,'test','test',NOW(),NOW())");
        device=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO storefront_devices(id,store_id,device_code,display_name,activation_token_hash,created_at,updated_at) VALUES(?,1,'test','test',?,NOW(),NOW())",device,"d".repeat(64));
    }
    @AfterAll void close(){if(db!=null)db.close();}
    String journey(String user) {
        String id=UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO storefront_journeys(id,store_id,device_id,principal_type,visitor_id,conversation_id,scoped_user_id,started_at,last_activity_at,expires_at)
                VALUES(?,1,?,'GUEST',?,?,?,NOW(),NOW(),TIMESTAMPADD(HOUR,1,NOW()))
                """,id,device,UUID.randomUUID().toString(),UUID.randomUUID().toString(),user);
        return id;
    }
    String request(String journey) {
        String id=UUID.randomUUID().toString();
        turns.enqueue(journey,id,"MESSAGE",StorefrontTurnStore.fingerprint(id),Map.of(),
                Map.of("role","user","text","试穿这套","attachments",List.of()));
        return id;
    }
    void receipt(String journey,String planUser,String receiptUser,String request,String task) {
        String plan=UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO agent_plans(plan_id,journey_id,scoped_user_id,goal_action,mode,status,fact_version,policy_version,goal_json,expires_at)
                VALUES(?,?,?,'TRY_ON','NORMAL','RUNNING','test','test','{}',TIMESTAMPADD(HOUR,1,NOW()))
                """,plan,journey,planUser);
        jdbc.update("INSERT INTO agent_plan_receipts(task_id,scoped_user_id,plan_id,revision,request_id,status) VALUES(?,?,?,1,?,'RUNNING')",task,receiptUser,plan,request);
    }
    @Test void historyExposesStableIdentityWithoutChangingStoredPayload() {
        String j=journey("user-history"),r=request(j);
        var first=turns.timeline(j).getFirst();var second=turns.timeline(j).getFirst();
        assertThat(first.path("requestId").asText()).isEqualTo(r);
        assertThat(first.path("timelineId").asLong()).isPositive();
        assertThat(first.path("createdAt").asText()).isNotBlank();
        assertThat(second).isEqualTo(first);
        assertThat(jdbc.queryForObject("SELECT payload_json FROM storefront_web_timeline WHERE journey_id=?",String.class,j)).doesNotContain("timelineId");
    }
    @Test void multipleTasksRetainTheirOwnOriginalRequestAcrossLaterRequests() {
        String u="user-events",j=journey(u),a=request(j),b=request(j);
        receipt(j,u,u,a,"event-task-a");receipt(j,u,u,b,"event-task-b");request(j);
        assertThat(turns.eventOrigins(j,u,List.of("event-task-b","event-task-a","unknown")))
                .containsExactlyInAnyOrderEntriesOf(Map.of("event-task-a",a,"event-task-b",b));
        assertThat(turns.eventOrigins(j,u,List.of())).isEmpty();
    }
    @Test void earlierJourneyForeignPlanAndUnownedReceiptCannotBindCurrentMessages() {
        String u="same-member",old=journey(u),current=journey(u),foreign=journey("other-user");
        receipt(old,u,u,request(old),"old-journey-task");
        receipt(foreign,"other-user",u,request(foreign),"foreign-task");
        receipt(current,u,"other-user",request(current),"wrong-receipt-user");
        receipt(current,"other-user",u,request(current),"wrong-plan-user");
        assertThat(turns.eventOrigins(current,u,List.of("old-journey-task","foreign-task","wrong-receipt-user","wrong-plan-user"))).isEmpty();
    }
}
