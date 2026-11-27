package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.example.ykdsummer.testsupport.IsolatedMySqlTestDatabase;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="PERSISTENCE_INTEGRATION",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StorefrontPhotoRetryDatabaseTest {
    @TempDir Path root;IsolatedMySqlTestDatabase db;JdbcTemplate jdbc;AgentRecoveryStore recovery;
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    String journey,user,id;LocalImageAssetStore images;TemporaryGarmentReferenceStore refs;TemporaryGarmentImageAnalyzer analyzer;
    StorefrontPhotoObservationService observations;TemporaryGarmentImageAnalyzer.Result full;
    @BeforeAll void init(){db=IsolatedMySqlTestDatabase.openFromEnvironment();jdbc=new JdbcTemplate(db.dataSource());recovery=new AgentRecoveryStore(jdbc,json,new DataSourceTransactionManager(db.dataSource()));jdbc.update("INSERT INTO storefront_stores(id,store_code,display_name,created_at,updated_at) VALUES(1,'photo-retry-test','test',NOW(),NOW())");}
    @AfterAll void close(){if(db!=null)db.close();}
    @BeforeEach void setup()throws Exception{
        journey=UUID.randomUUID().toString();user="fixture:"+journey;id=UUID.randomUUID().toString();String device=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO storefront_devices(id,store_id,device_code,display_name,activation_token_hash,created_at,updated_at) VALUES(?,1,?,?,?,NOW(),NOW())",device,device,"test",UUID.randomUUID().toString().replace("-","").repeat(2));
        jdbc.update("INSERT INTO storefront_journeys(id,store_id,device_id,principal_type,visitor_id,conversation_id,scoped_user_id,started_at,last_activity_at,expires_at) VALUES(?,1,?,'GUEST',?,?,?,NOW(),NOW(),TIMESTAMPADD(HOUR,1,NOW()))",journey,device,UUID.randomUUID().toString(),UUID.randomUUID().toString(),user);
        var bitmap=new java.awt.image.BufferedImage(240,400,java.awt.image.BufferedImage.TYPE_INT_RGB);
        for(int y=0;y<400;y++)for(int x=0;x<240;x++)bitmap.setRGB(x,y,new java.awt.Color(50+x/2,40+y/3,70+(x+y)%130).getRGB());
        var out=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(bitmap,"png",out);
        images=new LocalImageAssetStore(root);refs=new TemporaryGarmentReferenceStore();analyzer=mock(TemporaryGarmentImageAnalyzer.class);
        var source=images.saveIncoming(user,"original",out.toByteArray(),"image/png");var timeline=images.saveIncoming("storefront-timeline:"+journey,"original",out.toByteArray(),"image/png");
        full=new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,"scope","turn",source.assetId(),source.version(),source.contentHash(),"photo",List.of(garment("top","TOP","BLACK","AUTO_VERIFIED"),garment("pants","BOTTOM","GRAY","AUTO_VERIFIED")));
        jdbc.update("INSERT INTO storefront_photo_observations(observation_id,journey_id,scoped_user_id,source_request_id,timeline_asset_id,timeline_asset_version,source_asset_id,source_asset_version,analysis_version,status,result_json,uploaded_at,expires_at) VALUES(?,?,?,?,?,?,?,?,?,'FAILED',?,NOW(),TIMESTAMPADD(HOUR,1,NOW()))",id,journey,user,UUID.randomUUID().toString(),timeline.assetId(),timeline.version(),source.assetId(),source.version(),StorefrontPhotoObservationService.VERSION,json.writeValueAsString(full));
        var consent=mock(StorefrontPhotoConsentStore.class);when(consent.isGranted(eq(journey),any())).thenReturn(true);
        observations=new StorefrontPhotoObservationService(jdbc,json,images,analyzer,refs,mock(StorefrontTurnStore.class),consent,new StorefrontProperties());
        ReflectionTestUtils.setField(observations,"recoveryStore",recovery);
    }
    @AfterEach void stop(){observations.close();}
    TemporaryGarmentImageAnalyzer.Garment garment(String id,String category,String color,String source){
        var e=new PhotoGarmentEvidence(color,category,"REGULAR","",BigDecimal.ONE,BigDecimal.ONE,List.of(),"REGION",null,"READY","verified",source);
        return new TemporaryGarmentImageAnalyzer.Garment(id,category,color,"SOLID",category,"",BigDecimal.ONE,"REGULAR",BigDecimal.ONE,e);
    }
    @Test void explicitRetryUsesNewBudgetButDuplicateAndAutomaticRedeliveryNeverRefundIt(){
        var old=observations.latest(journey,user).orElseThrow();var exhausted=new AgentExecutionBudget(8,8);recovery.attach(exhausted,journey,user,StorefrontPhotoObservationService.budgetKey(old),k->true);
        jdbc.update("UPDATE agent_request_recovery SET deadline_at=TIMESTAMPADD(MINUTE,-10,NOW()),model_calls=3 WHERE journey_id=?",journey);
        var expired=new AgentExecutionBudget(8,8);recovery.attach(expired,journey,user,StorefrontPhotoObservationService.budgetKey(old),k->true);assertThat(expired.tryReserveModelRequest()).isFalse();
        String request=UUID.randomUUID().toString();assertThat(observations.retry(journey,user,id,request)).isTrue();assertThat(observations.retry(journey,user,id,request)).isTrue();
        var fresh=observations.latest(journey,user).orElseThrow();assertThat(fresh.generation()).isEqualTo(1);assertThat(fresh.result()).isEqualTo(old.result());assertThat(fresh.expiresAt()).isEqualTo(old.expiresAt());
        var newBudget=new AgentExecutionBudget(8,8);recovery.attach(newBudget,journey,user,StorefrontPhotoObservationService.budgetKey(fresh),k->true);assertThat(newBudget.tryReserveModelRequest()).isTrue();
        var redelivered=new AgentExecutionBudget(8,8);recovery.attach(redelivered,journey,user,StorefrontPhotoObservationService.budgetKey(fresh),k->true);assertThat(redelivered.modelRequestsUsed()).isEqualTo(1);
        jdbc.update("UPDATE agent_request_recovery SET deadline_at=TIMESTAMPADD(MINUTE,-1,NOW()) WHERE journey_id=? AND request_id=?",journey,StorefrontPhotoObservationService.budgetKey(fresh));
        var late=new AgentExecutionBudget(8,8);recovery.attach(late,journey,user,StorefrontPhotoObservationService.budgetKey(fresh),k->true);assertThat(late.tryReserveModelRequest()).isFalse();
        assertThat(observations.retry(journey,user,id,UUID.randomUUID().toString())).isFalse(); // Already queued; a fresh click cannot reset in-flight work.
    }
    @ParameterizedTest @ValueSource(strings={"AGENT_ROUND_LIMIT","UNAVAILABLE"})
    void failedRetryKeepsLastGoodInventoryAndOriginalExpiry(String mode)throws Exception{
        var before=observations.latest(journey,user).orElseThrow();assertThat(observations.retry(journey,user,id,UUID.randomUUID().toString())).isTrue();
        jdbc.update("UPDATE storefront_photo_observations SET status='RUNNING',lease_owner='fixture-lease',lease_until=TIMESTAMPADD(SECOND,45,NOW()),attempt_count=1 WHERE observation_id=?",id);
        if(mode.equals("AGENT_ROUND_LIMIT"))when(analyzer.observe(eq(user),anyString(),anyString(),anyInt())).thenThrow(new AiGatewayException(AiGatewayException.Kind.AGENT_ROUND_LIMIT));
        else when(analyzer.observe(eq(user),anyString(),anyString(),anyInt())).thenReturn(new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.UNAVAILABLE,full.schemaVersion(),full.userScope(),full.turnBinding(),full.assetId(),full.version(),full.contentHash(),"unavailable",List.of()));
        ReflectionTestUtils.invokeMethod(observations,"run",id,"fixture-lease");var after=observations.latest(journey,user).orElseThrow();
        assertThat(after.status()).isEqualTo("FAILED");assertThat(after.failureCode()).isEqualTo(mode);assertThat(after.result()).isEqualTo(before.result());assertThat(after.expiresAt()).isEqualTo(before.expiresAt());
        assertThat(observations.failureMessage(after)).doesNotContain("没识别清楚","不够清晰");
    }
    @Test void completeInventoryRetainsBothSlotsAndEarlierHumanDecisionAfterChangingDirection()throws Exception{
        var workflow=new PhotoRecognitionWorkflow(jdbc,json,images,refs);
        try(var owner=RecommendationPreferenceContext.open(user,journey,"direction")){
            workflow.record(user,"保留裤子",full);var row=jdbc.queryForMap("SELECT id,original_json FROM fashion_photo_recognitions WHERE journey_id=?",journey);String recognition=row.get("id").toString();
            var confirmedBottom=StorefrontPhotoObservationService.withGarments(full,List.of(garment("pants","BOTTOM","WHITE","USER_CONFIRMED")),TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND);
            var decision=new PhotoRecognitionWorkflow.View(recognition,2,"READY","",confirmedBottom,"");
            jdbc.update("INSERT INTO fashion_photo_recognition_decisions(recognition_id,request_id,request_hash,previous_revision,result_json) VALUES(?,?,?,1,?)",recognition,UUID.randomUUID().toString(),"a".repeat(64),json.writeValueAsString(decision));
            var topOnly=StorefrontPhotoObservationService.withGarments(full,List.of(full.garments().getFirst()),TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION);
            workflow.activateObserved(user,"现在保留上衣",topOnly);
            assertThat(jdbc.queryForObject("SELECT original_json FROM fashion_photo_recognitions WHERE id=?",String.class,recognition)).isEqualTo(row.get("original_json"));
            var inventory=workflow.completeInventory(journey,user,recognition);assertThat(inventory.garments()).hasSize(2);
            assertThat(inventory.garments().stream().filter(g->g.category().equals("BOTTOM")).findFirst().orElseThrow().color()).isEqualTo("WHITE");
        }
    }
    @Test void successfulButPartialRescanKeepsMissingSlotAndItsHumanColorDecision()throws Exception{
        var retained=StorefrontPhotoObservationService.withGarments(full,List.of(full.garments().getFirst(),garment("pants","BOTTOM","WHITE","USER_CONFIRMED")),TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND);
        jdbc.update("UPDATE storefront_photo_observations SET result_json=? WHERE observation_id=?",json.writeValueAsString(retained),id);
        assertThat(observations.retry(journey,user,id,UUID.randomUUID().toString())).isTrue();
        jdbc.update("UPDATE storefront_photo_observations SET status='RUNNING',lease_owner='fixture-lease',lease_until=TIMESTAMPADD(SECOND,45,NOW()),attempt_count=1 WHERE observation_id=?",id);
        var partial=StorefrontPhotoObservationService.withGarments(full,List.of(garment("new-top-id","TOP","BLUE","AUTO_VERIFIED")),TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND);
        when(analyzer.observe(eq(user),anyString(),anyString(),anyInt())).thenReturn(partial);
        ReflectionTestUtils.invokeMethod(observations,"run",id,"fixture-lease");
        var saved=observations.result(observations.latest(journey,user).orElseThrow());assertThat(saved.garments()).hasSize(2);
        assertThat(saved.garments().stream().filter(g->g.category().equals("BOTTOM")).findFirst().orElseThrow().color()).isEqualTo("WHITE");
        assertThat(saved.garments().stream().filter(g->g.category().equals("TOP")).findFirst().orElseThrow().anchorId()).isEqualTo("top");
    }
}
