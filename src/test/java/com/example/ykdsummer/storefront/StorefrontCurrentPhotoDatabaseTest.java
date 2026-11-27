package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.example.ykdsummer.localchat.LocalChatIngressService;
import com.example.ykdsummer.testsupport.IsolatedMySqlTestDatabase;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.*;
import java.sql.Timestamp;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="PERSISTENCE_INTEGRATION",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StorefrontCurrentPhotoDatabaseTest {
    IsolatedMySqlTestDatabase database;
    JdbcTemplate jdbc;
    TransactionTemplate tx;
    StorefrontTurnStore turns;
    JdbcStorefrontIdentityRepository identities;
    ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    @TempDir Path directory;
    LocalImageAssetStore images;
    String journey, user;
    @BeforeAll void open() {
        database=IsolatedMySqlTestDatabase.openFromEnvironment(); jdbc=new JdbcTemplate(database.dataSource());
        tx=new TransactionTemplate(new DataSourceTransactionManager(database.dataSource()));
        identities=new JdbcStorefrontIdentityRepository(jdbc,tx); turns=new StorefrontTurnStore(jdbc,tx,json);
        jdbc.update("INSERT INTO storefront_stores(id,store_code,display_name,created_at,updated_at) VALUES(1,'test','test',NOW(),NOW())");
        jdbc.update("INSERT INTO storefront_devices(id,store_id,device_code,display_name,activation_token_hash,created_at,updated_at) VALUES(?,1,'test','test',?,NOW(),NOW())",UUID.randomUUID().toString(),"d".repeat(64));
    }
    @AfterAll void close(){if(database!=null)database.close();}
    @BeforeEach void setup() {
        journey=UUID.randomUUID().toString(); user="storefront:guest:"+journey; images=new LocalImageAssetStore(directory);
        String device=jdbc.queryForObject("SELECT id FROM storefront_devices LIMIT 1",String.class);
        jdbc.update("""
            INSERT INTO storefront_journeys(id,store_id,device_id,principal_type,visitor_id,conversation_id,scoped_user_id,started_at,last_activity_at,expires_at)
            VALUES(?,1,?,'GUEST',?,?,?,NOW(),NOW(),TIMESTAMPADD(HOUR,1,NOW()))
            """,journey,device,UUID.randomUUID().toString(),UUID.randomUUID().toString(),user);
        jdbc.update("""
            INSERT INTO storefront_sessions(session_key_hash,store_id,device_id,principal_type,journey_id,scoped_user_id,created_at,last_seen_at,expires_at)
            VALUES(?,1,?,'GUEST',?,?,NOW(),NOW(),TIMESTAMPADD(HOUR,1,NOW()))
            """,sessionHash(),device,journey,user);
    }
    String sessionHash(){return StorefrontTurnStore.fingerprint(journey);}
    @Test void garmentHistoryReadsHundredVersionsAndSuccessfulUnpairedSelectionWithoutCrossingJourneys()throws Exception {
        var catalog=mock(com.example.ykdsummer.fashion.application.FashionDatasetCandidateService.class);
        for(int n=0;n<100;n++) {
            String code="shirt-"+n;
            var c=new com.example.ykdsummer.fashion.domain.FashionExternalCandidate(code,code,"TOP","SHIRT","UNISEX","BLUE",List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,"image-"+n,1,"image/png","","hash-"+n);
            when(catalog.findByCandidateCode(code)).thenReturn(Optional.of(c));
            var g=new com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,code,code,"UPPER","TOP","BLUE","owner",c.imageAssetId(),1);
            var option=new com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore.Option(1,List.of(g),"history","CATALOG",List.of());
            jdbc.update("INSERT INTO storefront_outfit_versions(journey_id,source_request_id,scoped_user_id,option_json,board_json,created_at) VALUES(?,?,?,?,?,?)",journey,UUID.randomUUID().toString(),user,json.writeValueAsString(option),"{}",Timestamp.from(Instant.now().minusSeconds(200-n)));
        }
        var unpaired=new com.example.ykdsummer.fashion.domain.FashionExternalCandidate("unpaired","未配套的上衣","TOP","SHIRT","UNISEX","WHITE",List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,"unpaired-image",2,"image/png","","unpaired-hash");
        when(catalog.findByCandidateCode("unpaired")).thenReturn(Optional.of(unpaired));
        var action=AiArtifact.SelectionAction.catalogCandidate("unpaired-batch","unpaired",1);
        String selected=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO storefront_web_timeline(journey_id,request_id,role,payload_json,created_at) VALUES(?,?,'assistant',?,?)",journey,UUID.randomUUID().toString(),json.writeValueAsString(Map.of("attachments",List.of(Map.of("selectionAction",action,"candidateSnapshot",com.example.ykdsummer.fashion.domain.FashionCandidateSnapshot.of(unpaired,"q"))))),Timestamp.from(Instant.now().minusSeconds(5)));
        jdbc.update("INSERT INTO storefront_web_request(journey_id,request_id,request_kind,request_hash,status,http_status,payload_json,response_json) VALUES(?,?,'SELECT',?,'COMPLETE',200,?,?)",journey,selected,"a".repeat(64),json.writeValueAsString(Map.of("action",action)),"{\"accepted\":true}");
        var history=new StorefrontGarmentHistoryService(jdbc,json,catalog);
        var found=history.selected(journey,user);
        assertThat(found).hasSize(101);assertThat(found.getFirst().candidateCode()).isEqualTo("unpaired");assertThat(found.getLast().candidateCode()).isEqualTo("shirt-0");
        assertThat(history.selected(journey,"different-user")).isEmpty();
        jdbc.update("UPDATE storefront_web_request SET response_json='{\"accepted\":false}' WHERE journey_id=? AND request_id=?",journey,selected);
        assertThat(history.selected(journey,user)).hasSize(100);
        jdbc.update("UPDATE storefront_journeys SET ended_at=NOW() WHERE id=?",journey);
        assertThat(history.selected(journey,user)).isEmpty();
    }
    StorefrontIdentityRepository.Session session(){return identities.activeSession(sessionHash(),Instant.now()).orElseThrow();}
    void photoWait() {
        jdbc.update("INSERT INTO storefront_pending_workflows(journey_id,action_code,source_request_id,outfit_fingerprint,expires_at) VALUES(?,'TRY_ON_SELECTED_OUTFIT',?,?,TIMESTAMPADD(HOUR,1,NOW()))",journey,UUID.randomUUID().toString(),"f".repeat(64));
    }
    @Test void modelPersistsAcrossReloadAndActivityRenewalButNeverCrossesAnEndedOrForeignJourney() {
        var store=new StorefrontPersonPhotoStore(jdbc);
        store.save(new StorefrontPersonPhotoStore.Photo(journey,user,"request","person",1,"h".repeat(64),"template","READY","",Instant.now().plusSeconds(10)));
        assertThat(new StorefrontPersonPhotoStore(jdbc).current(journey,user)).isPresent();
        Instant now=Instant.now(), later=now.plusSeconds(7200);
        assertThat(identities.touchActivity(sessionHash(),journey,now,later,later)).isTrue();
        assertThat(store.current(journey,user).orElseThrow().expiresAt()).isAfterOrEqualTo(later.minusMillis(1));
        assertThat(store.current(journey,"other")).isEmpty();
        jdbc.update("UPDATE storefront_journeys SET ended_at=NOW() WHERE id=?",journey);
        assertThat(store.current(journey,user)).isEmpty();
    }
    @Test void retakeDraftRetainsPendingOutfitThroughDispatchAndRejectsAnIdReusedForAnotherPurpose() throws Exception {
        var processor=new StorefrontMessageProcessor(mock(LocalChatIngressService.class),images,turns,json);
        var drafts=new StorefrontPhotoDraftService(jdbc,json,images,processor,tx,turns);
        String id=UUID.randomUUID().toString(); var photo=new AiImage("image/png",new byte[]{1,2,3});
        try {
            photoWait();
            drafts.create(session(),id,List.of(photo),StorefrontPhotoPurpose.REPLACE_PERSON);
            assertThat(jdbc.queryForObject("SELECT photo_purpose FROM storefront_photo_drafts WHERE draft_id=?",String.class,id)).isEqualTo("REPLACE_PERSON");
            assertThat(jdbc.queryForObject("SELECT workflow_action FROM storefront_photo_drafts WHERE draft_id=?",String.class,id)).isEqualTo("TRY_ON_SELECTED_OUTFIT");
            assertThatThrownBy(()->drafts.create(session(),id,List.of(photo),StorefrontPhotoPurpose.AUTO)).isInstanceOf(StorefrontPhotoDraftService.DraftFailure.class);
            jdbc.update("UPDATE storefront_photo_drafts SET due_at=TIMESTAMPADD(SECOND,-1,NOW()) WHERE draft_id=?",id);
            drafts.dispatchDue();
            for(int n=0;n<100 && turns.operation(journey,id)==null;n++)Thread.sleep(20);
            var op=turns.operation(journey,id); assertThat(op).isNotNull();
            String payload=jdbc.queryForObject("SELECT payload_json FROM storefront_web_request WHERE journey_id=? AND request_id=?",String.class,journey,id);
            var decoded=json.readValue(payload,StorefrontMessageProcessor.MessagePayload.class);
            assertThat(decoded.photoPurpose()).isEqualTo(StorefrontPhotoPurpose.REPLACE_PERSON);
            assertThat(decoded.workflowAction()).isEqualTo("TRY_ON_SELECTED_OUTFIT");
            assertThat(decoded.workflowOutfitFingerprint()).isEqualTo("f".repeat(64));
        } finally {drafts.shutdown();}
    }
    @Test void ordinaryReferenceUploadDoesNotInheritAPendingTryOnButExplicitTryOnDoes() {
        photoWait();
        var processor=new StorefrontMessageProcessor(mock(LocalChatIngressService.class),images,turns,json);
        var photo=new AiImage("image/png",new byte[]{2,4,6});
        String ordinary=UUID.randomUUID().toString(), fitting=UUID.randomUUID().toString();
        processor.enqueue(journey,user,ordinary,"帮我看这件衣服",null,List.of(photo),StorefrontPhotoPurpose.AUTO);
        processor.enqueue(journey,user,fitting,"",null,List.of(photo),StorefrontPhotoPurpose.TRY_ON);
        assertThat(payload(ordinary).path("workflowAction").asText()).isEmpty();
        assertThat(payload(fitting).path("workflowAction").asText()).isEqualTo("TRY_ON_SELECTED_OUTFIT");
    }
    com.fasterxml.jackson.databind.JsonNode payload(String request) {
        try{return json.readTree(jdbc.queryForObject("SELECT payload_json FROM storefront_web_request WHERE journey_id=? AND request_id=?",String.class,journey,request));}
        catch(Exception e){throw new IllegalStateException(e);}
    }
    @Test void oldTryOnUploadDoesNotReopenDirectionButOrdinaryRecognitionStillDoes() {
        var refs=new TemporaryGarmentReferenceStore(); var workflow=new PhotoRecognitionWorkflow(jdbc,json,images,refs);
        String request=UUID.randomUUID().toString(); var image=images.saveIncoming(user,"internal source hint",new byte[]{3,6,9},"image/png");
        String binding=LocalImageAssetStore.sha256((LocalRequestIdentity.messageId(user,request)+"\n"+image.prompt()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var waiting=new TemporaryGarmentImageAnalyzer.Result(TemporaryGarmentImageAnalyzer.Status.NEEDS_DIRECTION,TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                com.example.ykdsummer.common.security.OpaqueUserKey.from(user),binding,image.assetId(),1,image.contentHash(),PhotoMatchingIntent.QUESTION,List.of());
        try(var scope=RecommendationPreferenceContext.open(user,journey)){workflow.record(user,"",waiting);}
        assertThat(workflow.pending(journey,user)).isTrue();
        turns.enqueue(journey,request,"MESSAGE","a".repeat(64),Map.of("workflowAction","TRY_ON_TEMPORARY_OUTFIT"),Map.of());
        assertThat(workflow.pending(journey,user)).isFalse();
        jdbc.update("UPDATE storefront_web_request SET payload_json='{}' WHERE journey_id=? AND request_id=?",journey,request);
        assertThat(workflow.pending(journey,user)).isTrue();
    }
    @Test void savingGuideFieldsPreservesMainSearchProvenanceAndReplacesTheWholeQuery()throws Exception {
        var c=new com.example.ykdsummer.fashion.application.FashionSearchPlanVerifier.Verification("REFINE",Set.of(),Set.of());
        var plan=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of("search_temporary_garment_candidates"),"","SEARCH_TEMPORARY_GARMENT","SEARCH_EXTERNAL_CANDIDATES",Set.of(),List.of(),"TEMPORARY_IMAGE","BOTTOM",new LlmToolRoutePlanner.Constraints("PANTS",Set.of(),Set.of()),List.of(),false,1);
        var source=new com.example.ykdsummer.fashion.application.SearchEvidenceContext.Source(user,journey,"prior-request","长裤",plan,System.currentTimeMillis(),true);
        var initial=json.createObjectNode();initial.set("mainSearch",json.valueToTree(source));initial.put("otherOwnerExtension","keep-me");
        initial.set("query",json.readTree("{\"category\":\"PANTS\",\"shape\":{\"LENGTH\":\"FULL_LENGTH\"}}"));
        jdbc.update("INSERT INTO fashion_visual_guide_state(journey_id,scoped_user_id,request_version,state_json) VALUES(?,?,?,?)",journey,user,"prior-request",json.writeValueAsString(initial));
        var guide=new StorefrontVisualGuideService(jdbc,json,mock(LlmToolRoutePlanner.class),turns,mock(com.example.ykdsummer.fashion.application.FashionDatasetCandidateService.class),mock(com.example.ykdsummer.fashion.application.FashionExternalSelectionStore.class),mock(com.example.ykdsummer.fashion.application.FashionRecommendationPreferences.class),mock(com.example.ykdsummer.fashion.application.VisualMemoryPolicyStore.class),mock(com.example.ykdsummer.weather.StoreWeatherPolicy.class),mock(StorefrontCandidateFeedbackService.class),mock(com.example.ykdsummer.fashion.application.FashionSearchContextStore.class));
        var q=new StorefrontVisualGuideService.Query("TOP","","","","","","",false,false,"");
        var state=new StorefrontVisualGuideService.State("guide-request",q,null,false,List.of(),List.of(),Set.of(),List.of());
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(guide,"save",new StorefrontTurnStore.Operation(journey,"guide-request","MESSAGE","{}",user),state);
        var saved=json.readTree(jdbc.queryForObject("SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=?",String.class,journey));
        assertThat(saved.path("mainSearch")).isEqualTo(initial.path("mainSearch"));assertThat(saved.path("otherOwnerExtension").asText()).isEqualTo("keep-me");
        assertThat(saved.path("query").path("category").asText()).isEqualTo("TOP");assertThat(saved.path("query").path("shape").isEmpty()).isTrue();
        try(var owner=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open(user,journey,"next-request")) {
            var sheets=new StorefrontSearchSheetStore(jdbc,json,mock(com.example.ykdsummer.fashion.application.FashionSearchContextStore.class));
            assertThat(sheets.previousEvidence()).isEqualTo(source);
        }
    }

    @Test void rejectedParentReservationDoesNotSpendARequestCallInTheRealDatabase(){
        var store=new com.example.ykdsummer.ai.orchestration.AgentRecoveryStore(jdbc,json,new DataSourceTransactionManager(database.dataSource()));
        var budget=new com.example.ykdsummer.ai.orchestration.AgentExecutionBudget(8,8);
        store.attach(budget,journey,user,"quota-test",kind->false);
        assertThat(budget.tryReserveModelRequest()).isFalse();assertThat(budget.modelRequestsUsed()).isZero();
        assertThat(jdbc.queryForObject("SELECT model_calls FROM agent_request_recovery WHERE journey_id=? AND request_id='quota-test'",Integer.class,journey)).isZero();
        var restored=new com.example.ykdsummer.ai.orchestration.AgentExecutionBudget(8,8);store.attach(restored,journey,user,"quota-test",kind->true);
        for(int i=0;i<8;i++)assertThat(restored.tryReserveModelRequest()).isTrue();assertThat(restored.tryReserveModelRequest()).isFalse();
        assertThat(jdbc.queryForObject("SELECT model_calls FROM agent_request_recovery WHERE journey_id=? AND request_id='quota-test'",Integer.class,journey)).isEqualTo(8);
    }

}
