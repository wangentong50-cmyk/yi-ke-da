package com.example.ykdsummer.storefront;

import com.example.ykdsummer.testsupport.IsolatedMySqlTestDatabase;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="PERSISTENCE_INTEGRATION",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StorefrontBackgroundBoardDatabaseTest {
    IsolatedMySqlTestDatabase db;
    JdbcTemplate jdbc;
    StorefrontTurnStore turns;
    String journey, user;
    @BeforeAll void open(){
        db=IsolatedMySqlTestDatabase.openFromEnvironment();jdbc=new JdbcTemplate(db.dataSource());
        turns=new StorefrontTurnStore(jdbc,new TransactionTemplate(new DataSourceTransactionManager(db.dataSource())),new ObjectMapper());
        jdbc.update("INSERT INTO storefront_stores(id,store_code,display_name,created_at,updated_at) VALUES(1,'test','test',NOW(),NOW())");
        jdbc.update("INSERT INTO storefront_devices(id,store_id,device_code,display_name,activation_token_hash,created_at,updated_at) VALUES(?,1,'test','test',?,NOW(),NOW())",UUID.randomUUID().toString(),"d".repeat(64));
    }
    @AfterAll void close(){if(db!=null)db.close();}
    @BeforeEach void setup(){
        jdbc.update("DELETE FROM storefront_web_timeline");jdbc.update("DELETE FROM storefront_web_request");jdbc.update("DELETE FROM storefront_journeys");
        journey=UUID.randomUUID().toString();user="storefront:guest:"+journey;
        String device=jdbc.queryForObject("SELECT id FROM storefront_devices LIMIT 1",String.class);
        jdbc.update("""
            INSERT INTO storefront_journeys(id,store_id,device_id,principal_type,visitor_id,conversation_id,scoped_user_id,started_at,last_activity_at,expires_at)
            VALUES(?,1,?,'GUEST',?,?,?,NOW(),NOW(),TIMESTAMPADD(HOUR,1,NOW()))
            """,journey,device,UUID.randomUUID().toString(),UUID.randomUUID().toString(),user);
    }
    String select(String identity){
        String id=UUID.randomUUID().toString();turns.enqueue(journey,id,"SELECT",StorefrontTurnStore.fingerprint(id),java.util.Map.of(),java.util.Map.of());
        var op=turns.claimNext("w",Duration.ofMinutes(2));assertThat(op.requestId()).isEqualTo(id);
        turns.completeOperation(op,"w",200,java.util.Map.of("accepted",true),java.util.Map.of("role","assistant","text","已选中"),StorefrontTurnStore.WorkflowTransition.clear(),identity);
        return StorefrontTurnStore.boardRequestId(id);
    }
    @Test void acknowledgementAndContinuationCommitTogetherAndReplayDoesNotDuplicate(){
        String identity=StorefrontTurnStore.fingerprint("pair"),board=select(identity);
        assertThat(board).hasSize(36);assertThat(turns.latestBoard(journey,identity).requestId()).isEqualTo(board);
        assertThat(turns.latestBoard(journey,identity).state()).isEqualTo("QUEUED");
        assertThat(turns.activeOperations(journey)).isEmpty();
        var op=turns.claimNext("w",Duration.ofMinutes(2));assertThat(op.kind()).isEqualTo("AUTO_BOARD");
        assertThat(turns.claimNext("other",Duration.ofMinutes(2))).isNull();
    }
    @Test void waitingBackgroundYieldsToNewSelectionAndOldTaskIsSuperseded(){
        String identity=StorefrontTurnStore.fingerprint("old"),old=select(identity);
        var op=turns.claimNext("w",Duration.ofMinutes(2));turns.deferBoard(op,"w");
        String latest=select(StorefrontTurnStore.fingerprint("new"));
        assertThat(turns.operation(journey,old).response().path("superseded").asBoolean()).isTrue();
        assertThat(turns.latestBoard(journey,identity)).isNull();
        assertThat(turns.claimNext("w",Duration.ofMinutes(2)).requestId()).isEqualTo(latest);
    }
    @Test void endedAndForeignJourneysCannotPublish(){
        select(StorefrontTurnStore.fingerprint("pair"));var op=turns.claimNext("w",Duration.ofMinutes(2));
        assertThat(turns.boardPublicationAllowed(op)).isTrue();
        assertThat(turns.boardPublicationAllowed(new StorefrontTurnStore.Operation(journey,op.requestId(),op.kind(),op.payloadJson(),"other"))).isFalse();
        jdbc.update("UPDATE storefront_journeys SET ended_at=NOW() WHERE id=?",journey);
        turns.completeOperation(op,"w",200,java.util.Map.of(),java.util.Map.of("role","assistant","text","old image"));
        assertThat(turns.operation(journey,op.requestId()).response().path("superseded").asBoolean()).isTrue();
        assertThat(turns.timeline(journey)).hasSize(2);
    }
    @Test void queuedNewSelectionBlocksOldPublicationEvenBeforeSelectionRuns(){
        select(StorefrontTurnStore.fingerprint("old"));var op=turns.claimNext("w",Duration.ofMinutes(2));
        String id=UUID.randomUUID().toString();turns.enqueue(journey,id,"SELECT",StorefrontTurnStore.fingerprint(id),java.util.Map.of(),java.util.Map.of());
        assertThat(turns.boardPublicationAllowed(op)).isFalse();
        turns.completeOperation(op,"w",200,java.util.Map.of(),java.util.Map.of("role","assistant","text","old image"));
        assertThat(turns.operation(journey,op.requestId()).state()).isEqualTo("QUEUED");
        assertThat(turns.claimNext("w",Duration.ofMinutes(2)).requestId()).isEqualTo(id);
    }
    @Test void rejectedReplacementRetainsOldBackgroundTask(){
        String identity=StorefrontTurnStore.fingerprint("old"),boardId=select(identity);var board=turns.claimNext("w",Duration.ofMinutes(2));
        String id=UUID.randomUUID().toString();turns.enqueue(journey,id,"SELECT",StorefrontTurnStore.fingerprint(id),java.util.Map.of(),java.util.Map.of());
        assertThat(turns.latestBoard(journey,identity)).isNull();
        turns.deferOrDiscardBoard(board,"w");var replacement=turns.claimNext("w",Duration.ofMinutes(2));
        turns.completeOperation(replacement,"w",409,java.util.Map.of("accepted",false),java.util.Map.of("role","assistant","text","拒绝"));
        assertThat(turns.latestBoard(journey,identity).requestId()).isEqualTo(boardId);
        jdbc.update("UPDATE storefront_web_request SET lease_until=NULL WHERE request_id=?",boardId);
        assertThat(turns.claimNext("w",Duration.ofMinutes(2)).requestId()).isEqualTo(boardId);
    }
    @Test void expiredBackgroundLeaseRecoversWithoutPublishingUnknownFailure(){
        String id=select(StorefrontTurnStore.fingerprint("pair"));turns.claimNext("old",Duration.ofMinutes(2));
        jdbc.update("UPDATE storefront_web_request SET lease_until=TIMESTAMPADD(MINUTE,-1,NOW()) WHERE request_id=?",id);
        turns.markStaleUnknown(java.time.Instant.now());
        assertThat(turns.operation(journey,id).state()).isEqualTo("QUEUED");
        assertThat(turns.claimNext("new",Duration.ofMinutes(2)).requestId()).isEqualTo(id);
        assertThat(turns.timeline(journey)).hasSize(2);
    }
    @Test void expiredLeaseCannotCommitImageBeforeReconciliation(){
        String id=select(StorefrontTurnStore.fingerprint("pair"));var op=turns.claimNext("old",Duration.ofMinutes(2));
        jdbc.update("UPDATE storefront_web_request SET lease_until=TIMESTAMPADD(MINUTE,-1,NOW()) WHERE request_id=?",id);
        assertThatThrownBy(()->turns.completeOperation(op,"old",200,java.util.Map.of(),java.util.Map.of("role","assistant","text","old image")))
                .isInstanceOf(IllegalStateException.class);
        assertThat(turns.timeline(journey)).hasSize(2);
    }
}
