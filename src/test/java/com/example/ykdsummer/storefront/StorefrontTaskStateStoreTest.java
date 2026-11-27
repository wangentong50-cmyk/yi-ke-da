package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.localchat.LocalChatController;
import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;

class StorefrontTaskStateStoreTest {
    JdbcTemplate jdbc;StorefrontTaskStateStore store;
    VisualRecommendationContext visualScope;EffectiveColorContext colorScope;
    @BeforeEach void setup(){
        visualScope=VisualRecommendationContext.open(null);colorScope=EffectiveColorContext.open(EffectiveColorPolicy.empty());
        // H2 uses text JSON storage. Application SQL/values otherwise run against a real relational database.
        jdbc=new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1","sa","")){
            @Override public int update(String sql,Object...args){if(sql.startsWith("UPDATE fashion_visual_guide_state"))return 0;return super.update(sql.replace("CAST(? AS JSON)","?"),args);}
        };
        jdbc.execute("CREATE TABLE storefront_journeys(id VARCHAR PRIMARY KEY,scoped_user_id VARCHAR)");jdbc.update("INSERT INTO storefront_journeys VALUES('j','u')");
        jdbc.execute("CREATE TABLE storefront_web_request(journey_id VARCHAR,request_id VARCHAR,status VARCHAR,lease_owner VARCHAR,attempt_count INT,lease_until TIMESTAMP)");
        jdbc.execute("CREATE TABLE fashion_visual_guide_state(journey_id VARCHAR,scoped_user_id VARCHAR,request_version VARCHAR,state_json CLOB)");
        jdbc.execute("CREATE TABLE storefront_task_snapshots(scoped_user_id VARCHAR,journey_id VARCHAR,request_id VARCHAR,revision INT,fingerprint VARCHAR,snapshot_json CLOB,PRIMARY KEY(scoped_user_id,journey_id,request_id,revision))");
        jdbc.execute("CREATE TABLE storefront_task_checkpoints(scoped_user_id VARCHAR,journey_id VARCHAR,request_id VARCHAR,revision INT,stage VARCHAR,details_json CLOB,updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,PRIMARY KEY(scoped_user_id,journey_id,request_id,revision,stage))");
        store=new StorefrontTaskStateStore(jdbc,new ObjectMapper().findAndRegisterModules());
    }
    @AfterEach void cleanupScopes(){if(colorScope!=null)colorScope.close();if(visualScope!=null)visualScope.close();}
    FashionTaskSnapshot commit(String request,String color){return store.commit("u","j",request,Map.of("category","PANTS","color",color),EffectiveColorPolicy.empty(),null,Set.of());}
    @Test void clearIsARevisionAndCannotBeUndoneByAnOlderRequest(){
        var blue=commit("r1","BLUE");var clear=commit("r1","");var next=commit("r2","RED");
        assertThat(clear.revision()).isEqualTo(2);assertThat(commit("r1","").revision()).isEqualTo(2);
        assertThat(store.load("u","j","r1").orElseThrow().query()).containsEntry("color","");
        assertThat(store.load("u","j","r2").orElseThrow()).isEqualTo(next);
        assertThatThrownBy(()->store.verify(blue)).hasMessageContaining("revision changed");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM storefront_task_snapshots",Integer.class)).isEqualTo(3);
    }
    @Test void anotherUsersTaskAndAnExpiredWorkerCannotBePublished(){
        assertThatThrownBy(()->store.commit("foreign","j","r",Map.of(),EffectiveColorPolicy.empty(),null,Set.of())).hasMessageContaining("FOREIGN");
        try(var lease=GarmentTaskContext.open("worker",2)){
            assertThatThrownBy(()->commit("r","")).hasMessageContaining("LEASE_CHANGED");
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM storefront_task_snapshots",Integer.class)).isZero();
    }
    @Test void nestedTemporaryScopesCannotRestoreThePreviousConfirmedColor(){
        var old=new VisualRecommendationContext.State(Set.of(),g->false,"",new VisualRecommendationContext.Facts(Map.of("color","BLUE"),null,false));
        try(var run=FashionTaskExecution.open("u","j","r");var rootVisual=VisualRecommendationContext.open(old);var rootColor=EffectiveColorContext.open(EffectiveColorPolicy.empty())){
            try(var innerVisual=VisualRecommendationContext.open(old);var innerColor=EffectiveColorContext.open(EffectiveColorPolicy.empty())){commit("r","");}
            assertThat(VisualRecommendationContext.facts().query()).containsEntry("color","");
            assertThat(FashionTaskExecution.snapshot().query()).containsEntry("color","");
        }
        assertThat(FashionTaskExecution.snapshot()).isNull();assertThat(VisualRecommendationContext.active()).isFalse();
    }
    @Test void uncommittedTemporaryFiltersStillRestoreNormally(){
        var old=new VisualRecommendationContext.State(Set.of(),g->false,"",new VisualRecommendationContext.Facts(Map.of("color","BLUE"),null,false));
        try(var run=FashionTaskExecution.open("u","j","r");var visual=VisualRecommendationContext.open(old)){
            try(var inner=VisualRecommendationContext.open(new VisualRecommendationContext.State(Set.of(),g->true))){assertThat(VisualRecommendationContext.snapshot()).isNotSameAs(old);}
            assertThat(VisualRecommendationContext.snapshot()).isSameAs(old);
        }
    }
    @Test void immutableSnapshotsDoNotShareMutableNestedQueryMaps(){
        var shape=new HashMap<String,Object>();shape.put("LENGTH","FULL_LENGTH");var query=new HashMap<String,Object>();query.put("shape",shape);
        var s=store.commit("u","j","r",query,EffectiveColorPolicy.empty(),null,Set.of());shape.put("LENGTH","SHORTS_LENGTH");
        assertThat(((Map<?,?>)s.query().get("shape")).get("LENGTH")).isEqualTo("FULL_LENGTH");
        assertThatThrownBy(()->((Map<String,Object>)s.query().get("shape")).put("LENGTH","SHORTS_LENGTH")).isInstanceOf(UnsupportedOperationException.class);
    }
    @Test void foreignNestedExecutionCannotReadTheOtherRequest(){
        try(var run=FashionTaskExecution.open("u","j","r")){
            assertThatThrownBy(()->FashionTaskExecution.open("other","j","r")).hasMessageContaining("Foreign");
        }
    }
    @Test void resultCheckpointBindsTheSameVersionWithoutPublishingImages(){
        var s=commit("r","BLUE");var image=new LocalChatController.AttachmentView("裤子","image/png","data:image/png;base64,AQ==",1,SelectionAction.catalogCandidate("page","pants",1));
        store.stage("u","j","r",new LocalChatController.MessageView("IMAGE","找到裤子",List.of(image)));
        var raw=jdbc.queryForObject("SELECT details_json FROM storefront_task_checkpoints WHERE stage='RETRIEVED'",String.class);
        assertThat(raw).contains(s.fingerprint()).contains("readOnly").contains("找到裤子");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM storefront_task_checkpoints WHERE stage='DELIVERED'",Integer.class)).isZero();
    }
    @Test void paidOrUnselectableImagesCannotEnterReadOnlyRecovery(){
        commit("r","");store.stage("u","j","r",new LocalChatController.MessageView("IMAGE","已试穿",List.of(new LocalChatController.AttachmentView("试穿","image/png","data:image/png;base64,AQ==",0,null))));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM storefront_task_checkpoints WHERE stage='RETRIEVED'",Integer.class)).isZero();
    }
    @Test void deliveryRecoveryUsesSavedResultsAndOriginalQueryEvenAfterAnotherSearch(){
        commit("source","BLUE");var image=new LocalChatController.AttachmentView("裤子","image/png","data:image/png;base64,AQ==",1,SelectionAction.catalogCandidate("page","pants",1));
        store.stage("u","j","source",new LocalChatController.MessageView("IMAGE","已找到",List.of(image)));
        commit("later","RED");
        try(var run=FashionTaskExecution.open("u","j","retry")){
            var replay=store.resume("u","j","retry","source");assertThat(replay.attachments()).containsExactly(image);
            assertThat(FashionTaskExecution.snapshot().query()).containsEntry("color","BLUE");
        }
        assertThat(store.load("u","j","later").orElseThrow().query()).containsEntry("color","RED");
        assertThat(store.resume("foreign","j","bad","source")).isNull();
    }
    @Test void expiredOrSupersededResultsCannotBeRecovered(){
        commit("source","BLUE");var image=new LocalChatController.AttachmentView("裤子","image/png","data:image/png;base64,AQ==",1,SelectionAction.catalogCandidate("page","pants",1));
        store.stage("u","j","source",new LocalChatController.MessageView("IMAGE","已找到",List.of(image)));
        commit("source","RED");assertThat(store.resume("u","j","retry","source")).isNull();
        jdbc.update("UPDATE storefront_task_checkpoints SET updated_at=TIMESTAMPADD(HOUR,-1,CURRENT_TIMESTAMP)");store.discardExpiredRecoveryBytes();
        assertThat(store.hasStaged("u","j","source")).isFalse();
    }
}
