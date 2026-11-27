package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction;
import com.example.ykdsummer.testsupport.IsolatedMySqlTestDatabase;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="PERSISTENCE_INTEGRATION",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StorefrontActionContextDatabaseTest {
    IsolatedMySqlTestDatabase db;
    JdbcTemplate jdbc;
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    FashionSelectedOutfitStore outfits;
    FashionExternalSelectionStore external;
    TemporaryGarmentReferenceStore temporary;
    FashionSearchContextStore searches;
    LocalImageAssetStore images;
    StorefrontOutfitHistoryService history;
    StorefrontActionContextService contexts;
    StorefrontTurnStore turns;
    String journey,user;
    @BeforeAll void open(){
        db=IsolatedMySqlTestDatabase.openFromEnvironment();jdbc=new JdbcTemplate(db.dataSource());
        jdbc.update("INSERT INTO storefront_stores(id,store_code,display_name,created_at,updated_at) VALUES(1,'test','test',NOW(),NOW())");
        jdbc.update("INSERT INTO storefront_devices(id,store_id,device_code,display_name,activation_token_hash,created_at,updated_at) VALUES(?,1,'test','test',?,NOW(),NOW())",UUID.randomUUID().toString(),"d".repeat(64));
    }
    @AfterAll void close(){if(db!=null)db.close();}
    @BeforeEach void setup(){
        jdbc.update("DELETE FROM storefront_pending_workflows");jdbc.update("DELETE FROM storefront_web_timeline");jdbc.update("DELETE FROM storefront_web_request");jdbc.update("DELETE FROM storefront_journeys");
        journey=UUID.randomUUID().toString();user="storefront:guest:"+journey;
        String device=jdbc.queryForObject("SELECT id FROM storefront_devices LIMIT 1",String.class);
        jdbc.update("""
            INSERT INTO storefront_journeys(id,store_id,device_id,principal_type,visitor_id,conversation_id,scoped_user_id,started_at,last_activity_at,expires_at)
            VALUES(?,1,?,'GUEST',?,?,?,NOW(),NOW(),TIMESTAMPADD(HOUR,1,NOW()))
            """,journey,device,UUID.randomUUID().toString(),UUID.randomUUID().toString(),user);
        outfits=new FashionSelectedOutfitStore();external=new FashionExternalSelectionStore();
        temporary=new TemporaryGarmentReferenceStore();searches=new FashionSearchContextStore();images=mock(LocalImageAssetStore.class);
        when(images.find(anyString(),anyString(),anyInt())).thenReturn(Optional.of(mock(LocalImageAssetStore.StoredImage.class)));
        history=mock(StorefrontOutfitHistoryService.class);
        contexts=new StorefrontActionContextService(jdbc,json,outfits,external,temporary,searches,images,history);
        turns=new StorefrontTurnStore(jdbc,new TransactionTemplate(new DataSourceTransactionManager(db.dataSource())),json);
        turns.setActionContexts(contexts);
    }
    FashionSelectedOutfitStore.Option option(String name){
        return new FashionSelectedOutfitStore.Option(1,List.of(
            new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,name+"shirt",name+"上衣","UPPER","TOP","BLACK",user,name+"shirt-image",2),
            new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,name+"pants",name+"裤子","LOWER","BOTTOM","CHARCOAL",user,name+"pants-image",3)),name+"上衣 + 裤子","CATALOG",List.of());
    }
    void select(String name){
        var option=option(name);outfits.open(user,name,"CATALOG",List.of(option));outfits.select(user,1);outfits.markBoardsComposed(user,List.of(option));
    }
    String source(String... actions)throws Exception {
        String source=UUID.randomUUID().toString();
        var turn=new StorefrontAgentController.TimelineMessage("assistant","搭配已准备好",List.of(),Arrays.stream(actions).map(id->new QuickAction(id,id)).toList(),"");
        String value=json.writeValueAsString(turn);
        jdbc.update("INSERT INTO storefront_web_timeline(journey_id,request_id,role,payload_json) VALUES(?,?,'assistant',?)",journey,source,value);
        contexts.capture(new StorefrontTurnStore.Operation(journey,source,"SELECT","{}",user),value);
        return source;
    }
    StorefrontAgentController.WorkflowPayload payload(String action,String source,StorefrontActionContextService.Preview preview,boolean confirm){
        return new StorefrontAgentController.WorkflowPayload(action,source,preview.contextToken(),confirm);
    }
    void activate(StorefrontAgentController.WorkflowPayload p,String request){
        contexts.activate(new StorefrontTurnStore.Operation(journey,request,"WORKFLOW","{}",user),p);
    }
    @Test void currentButtonsProceedWithoutConfirmationAndPreparationDoesNotCreateAnOperation()throws Exception {
        select("原来");String source=source("TRY_ON_PHOTO");
        var preview=contexts.prepare(journey,user,source,"TRY_ON");
        assertThat(preview.confirmationRequired()).isFalse();
        contexts.validate(journey,user,payload("TRY_ON",source,preview,false));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM storefront_web_request",Integer.class)).isZero();
        assertThat(outfits.selected(user).orElseThrow().summary()).contains("原来");verifyNoInteractions(history);
    }
    @Test void oldTryOnAfterReturningToCandidatesMustConfirmThenRestoresExactOutfitAndWaitingPhoto()throws Exception {
        select("原来");String source=source("TRY_ON_PHOTO","DISLIKE");
        external.openRecommendation(user,"original-batch","anchor",List.of(new FashionExternalSelectionStore.RecommendationOption(1,"original-pants")));
        outfits.clear(user);
        var preview=contexts.prepare(journey,user,source,"TRY_ON_PHOTO");
        assertThat(preview.confirmationRequired()).isTrue();assertThat(preview.summary()).contains("原来");
        assertThatThrownBy(()->activate(payload("TRY_ON_PHOTO",source,preview,false),"one")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("确认");
        assertThat(outfits.selected(user)).isEmpty();
        activate(payload("TRY_ON_PHOTO",source,preview,true),"one");
        assertThat(outfits.selected(user).orElseThrow()).isEqualTo(option("原来"));
        assertThat(outfits.boardReadyForCurrentSelection(user)).isTrue();
        assertThat(external.currentRecommendation(user)).isEmpty();
        assertThat(turns.pendingTryOnPhoto(journey).sourceRequestId()).isEqualTo(source);
        verifyNoInteractions(history);verify(images,never()).readBytes(any());
    }
    @Test void confirmedOldFeedbackRestoresItsBatchInsteadOfTheNewerCandidate()throws Exception {
        select("原来");external.openRecommendation(user,"old-batch","",List.of(new FashionExternalSelectionStore.RecommendationOption(1,"old-pants")));external.selectOption(user,1);
        String source=source("DISLIKE");select("后来");external.openRecommendation(user,"new-batch","",List.of(new FashionExternalSelectionStore.RecommendationOption(1,"new-pants")));external.selectOption(user,1);
        var preview=contexts.prepare(journey,user,source,"DISLIKE");activate(payload("DISLIKE",source,preview,true),"feedback");
        assertThat(external.currentRecommendation(user).orElseThrow().recommendationId()).isEqualTo("old-batch");
        assertThat(external.currentRecommendation(user).orElseThrow().selectedRank()).isEqualTo(1);
        assertThat(outfits.selected(user).orElseThrow().summary()).contains("原来");
    }
    @Test void stateChangingWhileDialogOrQueuedRejectsWithoutRestoring()throws Exception {
        select("原来");String source=source("TRY_ON");outfits.clear(user);
        var preview=contexts.prepare(journey,user,source,"TRY_ON");select("后来");
        assertThatThrownBy(()->activate(payload("TRY_ON",source,preview,true),"queued")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("变化");
        assertThat(outfits.selected(user).orElseThrow().summary()).contains("后来");
    }
    @Test void sameApprovalCannotSubmitTwoDifferentRequests()throws Exception {
        select("原来");String source=source("TRY_ON");var preview=contexts.prepare(journey,user,source,"TRY_ON");var payload=payload("TRY_ON",source,preview,false);
        activate(payload,"one");activate(payload,"one");
        assertThatThrownBy(()->activate(payload,"two")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("已提交");
    }
    @Test void missingOriginWrongOwnerForgedActionAndTokenAreRejected()throws Exception {
        select("原来");String source=source("TRY_ON");
        assertThatThrownBy(()->contexts.prepare(journey,user,"","TRY_ON")).hasMessageContaining("缺少");
        assertThatThrownBy(()->contexts.prepare(journey,"other",source,"TRY_ON")).hasMessageContaining("找不到");
        assertThatThrownBy(()->contexts.prepare(journey,user,source,"DISLIKE")).hasMessageContaining("没有提供");
        assertThatThrownBy(()->activate(new StorefrontAgentController.WorkflowPayload("TRY_ON",source,"forged",true),"forged")).hasMessageContaining("更新");
        var preview=contexts.prepare(journey,user,source,"TRY_ON");
        assertThatThrownBy(()->activate(payload("TRY_ON_PHOTO",source,preview,false),"alias")).hasMessageContaining("更新");
    }
    @Test void expiredOriginalRecommendationNeverRestoresOverCurrentOutfit()throws Exception {
        select("原来");String source=source("TRY_ON");
        var saved=contexts.current(user);
        var expired=new FashionExternalSelectionStore.Recommendation("expired","",List.of(),1,Instant.now().minusSeconds(200),Instant.now().minusSeconds(1));
        var state=new StorefrontActionContextService.Checkpoint(saved.option(),saved.boardReady(),null,expired,saved.temporary(),null);
        jdbc.update("UPDATE storefront_action_contexts SET context_json=? WHERE journey_id=? AND source_request_id=?",json.writeValueAsString(new StorefrontActionContextService.Saved(state,"old","旧搭配","",false)),journey,source);
        select("后来");var preview=contexts.prepare(journey,user,source,"TRY_ON");
        assertThatThrownBy(()->activate(payload("TRY_ON",source,preview,true),"expired")).hasMessageContaining("过期");
        assertThat(outfits.selected(user).orElseThrow().summary()).contains("后来");
    }
    @Test void missingGarmentAssetDoesNotChangeCurrentSelection()throws Exception {
        select("原来");String source=source("TRY_ON");select("后来");
        when(images.find(user,"原来shirt-image",2)).thenReturn(Optional.empty());
        var preview=contexts.prepare(journey,user,source,"TRY_ON");
        assertThatThrownBy(()->activate(payload("TRY_ON",source,preview,true),"missing")).hasMessageContaining("原图");
        assertThat(outfits.selected(user).orElseThrow().summary()).contains("后来");
    }
    @Test void completedTurnCapturesPrivateContextWithoutLeakingItIntoTimelineOrResponse()throws Exception {
        select("原来");String id=UUID.randomUUID().toString();turns.enqueue(journey,id,"SELECT","hash",Map.of(),Map.of());
        var operation=turns.claimNext("worker",Duration.ofMinutes(2));
        var turn=new StorefrontAgentController.TimelineMessage("assistant","已选好",List.of(),List.of(new QuickAction("TRY_ON","试穿这套")),"");
        turns.completeOperation(operation,"worker",200,Map.of("accepted",true),turn);
        assertThat(contexts.prepare(journey,user,id,"TRY_ON").confirmationRequired()).isFalse();
        assertThat(turns.timeline(journey).toString()).doesNotContain("context_json","shirt-image","contextToken");
        assertThat(turns.operation(journey,id).response().toString()).isEqualTo("{\"accepted\":true}");
    }
    @Test void proofFromAnotherServiceInstanceOrRestartRequiresFreshConfirmation()throws Exception {
        select("原来");String source=source("TRY_ON");var preview=contexts.prepare(journey,user,source,"TRY_ON");
        var restarted=new StorefrontActionContextService(jdbc,json,outfits,external,temporary,searches,images,history);
        assertThatThrownBy(()->restarted.validate(journey,user,payload("TRY_ON",source,preview,false))).hasMessageContaining("更新");
        assertThat(restarted.prepare(journey,user,source,"TRY_ON").confirmationRequired()).isFalse();
    }
    @Test void whitespaceCannotBypassProtectedActionAndVersionedActionsKeepTheirOwnValidation() {
        assertThat(StorefrontActionContextService.guarded(" TRY_ON ")).isTrue();
        assertThat(StorefrontActionContextService.guarded(null)).isFalse();
        contexts.validate(journey,user,new StorefrontAgentController.WorkflowPayload("RESTORE_OUTFIT|owned"));
        assertThatThrownBy(()->contexts.validate(journey,user,new StorefrontAgentController.WorkflowPayload(" TRY_ON "))).hasMessageContaining("更新");
    }
    @Test void legacyCompleteOutfitCanBeConfirmedButIncompleteLegacyButtonsCannotGuessCurrent()throws Exception {
        select("原来");String source=source("TRY_ON","DISLIKE");
        jdbc.update("DELETE FROM storefront_action_contexts WHERE journey_id=?",journey);
        var board=Map.of("name","旧搭配","mediaType","image/png","dataUrl","/api/storefront/timeline-assets/board/1");
        jdbc.update("INSERT INTO storefront_outfit_versions(journey_id,source_request_id,scoped_user_id,option_json,board_json) VALUES(?,?,?,?,?)",
            journey,source,user,json.writeValueAsString(option("原来")),json.writeValueAsString(board));
        select("后来");var preview=contexts.prepare(journey,user,source,"TRY_ON");
        assertThat(preview.confirmationRequired()).isTrue();assertThat(preview.summary()).contains("原来");
        assertThatThrownBy(()->contexts.prepare(journey,user,source,"DISLIKE")).hasMessageContaining("缺少完整");
        when(history.restore(journey,user,source)).thenAnswer(invocation->{select("原来");return null;});
        activate(payload("TRY_ON",source,preview,true),"legacy");
        verify(history).restore(journey,user,source);assertThat(outfits.selected(user).orElseThrow().summary()).contains("原来");
    }
    @Test void currentLegacyBoardButtonUpgradesOnlyWhenOutfitAndFeedbackTargetStillMatch()throws Exception {
        select("原来");external.openRecommendation(user,"original-batch","",List.of(new FashionExternalSelectionStore.RecommendationOption(1,"原来pants")));external.selectOption(user,1);
        String source=source("DISLIKE");jdbc.update("DELETE FROM storefront_action_contexts WHERE journey_id=?",journey);
        jdbc.update("INSERT INTO storefront_outfit_versions(journey_id,source_request_id,scoped_user_id,option_json,board_json) VALUES(?,?,?,?,?)",journey,source,user,json.writeValueAsString(option("原来")),"{}");
        assertThat(contexts.prepare(journey,user,source,"DISLIKE").confirmationRequired()).isFalse();
        select("后来");var previous=contexts.prepare(journey,user,source,"DISLIKE");assertThat(previous.confirmationRequired()).isTrue();
        activate(payload("DISLIKE",source,previous,true),"old-feedback");
        assertThat(external.currentRecommendation(user).orElseThrow().recommendationId()).isEqualTo("original-batch");
        assertThat(outfits.selected(user).orElseThrow().summary()).contains("原来");
    }
}
