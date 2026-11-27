package com.example.ykdsummer.storefront;

import com.example.ykdsummer.testsupport.IsolatedMySqlTestDatabase;
import com.example.ykdsummer.fashion.application.FashionPipelineProgress;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="PERSISTENCE_INTEGRATION",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StorefrontProgressDatabaseTest {
 IsolatedMySqlTestDatabase db;JdbcTemplate jdbc;StorefrontTurnStore turns;String journey,request,device;
 @BeforeAll void open(){db=IsolatedMySqlTestDatabase.openFromEnvironment();jdbc=new JdbcTemplate(db.dataSource());turns=new StorefrontTurnStore(jdbc,new TransactionTemplate(new DataSourceTransactionManager(db.dataSource())),new ObjectMapper());}
 @AfterAll void close(){if(db!=null)db.close();}
 @BeforeEach void setup(){
  journey=UUID.randomUUID().toString();request=UUID.randomUUID().toString();device=UUID.randomUUID().toString();
  jdbc.update("INSERT INTO storefront_stores(store_code,display_name,status,created_at,updated_at) VALUES(?,?,'ACTIVE',NOW(6),NOW(6))",device,"test");long store=jdbc.queryForObject("SELECT id FROM storefront_stores WHERE store_code=?",Long.class,device);
  jdbc.update("INSERT INTO storefront_devices(id,store_id,device_code,display_name,activation_token_hash,status,created_at,updated_at) VALUES(?,?,'test','test',?,'ACTIVE',NOW(6),NOW(6))",device,store,StorefrontTurnStore.fingerprint(device));
  jdbc.update("INSERT INTO storefront_journeys(id,store_id,device_id,principal_type,visitor_id,conversation_id,scoped_user_id,started_at,last_activity_at,expires_at) VALUES(?,?,?,'GUEST',?,?,'test-owner',NOW(6),NOW(6),TIMESTAMPADD(HOUR,1,NOW(6)))",journey,store,device,UUID.randomUUID().toString(),UUID.randomUUID().toString());
  jdbc.update("INSERT INTO storefront_web_request(journey_id,request_id,request_kind,request_hash,status,lease_owner,lease_until,attempt_count) VALUES(?,?,'MESSAGE',?,'RUNNING','worker',TIMESTAMPADD(MINUTE,2,NOW(6)),1)",journey,request,"a".repeat(64));
 }
 StorefrontTurnStore.Operation op(){return new StorefrontTurnStore.Operation(journey,request,"MESSAGE","{}","test-owner");}
 FashionPipelineProgress.Update stage(String name){return new FashionPipelineProgress.Update(name,List.of(),0,"");}
 @Test void onlyCurrentLeaseAttemptCanPublishAndNotReplaceTheFinalResponse(){
  turns.progress(op(),"other",1,stage("RETRIEVING"));assertThat(turns.operation(journey,request).progress()).isNull();
  turns.progress(op(),"worker",1,stage("CHECKING_IMAGES"));assertThat(turns.operation(journey,request).progress().path("stage").asText()).isEqualTo("CHECKING_IMAGES");
  jdbc.update("UPDATE storefront_web_request SET attempt_count=2 WHERE journey_id=? AND request_id=?",journey,request);turns.progress(op(),"worker",1,stage("STYLING"));assertThat(turns.operation(journey,request).progress().path("stage").asText()).isEqualTo("CHECKING_IMAGES");
  jdbc.update("UPDATE storefront_web_request SET status='COMPLETE',response_json='{\"text\":\"done\"}' WHERE journey_id=? AND request_id=?",journey,request);turns.progress(op(),"worker",2,stage("STYLING"));assertThat(turns.operation(journey,request).response().path("text").asText()).isEqualTo("done");
 }
 @Test void backgroundFailureDoesNotErasePreviewOrPhaseAndEndedJourneyRejectsUpdates(){
  var preview=new FashionPipelineProgress.Update("CANDIDATES_READY",List.of(new FashionPipelineProgress.Preview("public","image/png","data:image/png;base64,AQI=")),0,"");turns.progress(op(),"worker",1,preview);turns.progress(op(),"worker",1,stage("CUTOUT_UNAVAILABLE"));var saved=turns.operation(journey,request).progress();assertThat(saved.path("stage").asText()).isEqualTo("CANDIDATES_READY");assertThat(saved.path("previews")).hasSize(1);assertThat(saved.path("notice").asText()).contains("候选推荐可继续");
  jdbc.update("UPDATE storefront_journeys SET ended_at=NOW(6) WHERE id=?",journey);turns.progress(op(),"worker",1,stage("STYLING"));assertThat(turns.operation(journey,request).progress().path("stage").asText()).isEqualTo("CANDIDATES_READY");
 }
}
