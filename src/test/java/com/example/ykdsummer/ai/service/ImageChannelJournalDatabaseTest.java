package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.testsupport.IsolatedMySqlTestDatabase;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="PERSISTENCE_INTEGRATION",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ImageChannelJournalDatabaseTest {
    @Test void optionalContractSurvivesAnotherDatabaseInstanceAndLegacyJsonWithoutItStillReads(){
        var j=data();j.references=new ImageRenderScope.References(user,"img_aaaaaaaaaaaa",2,"img_bbbbbbbbbbbb",4,"OUTFIT_TOP_AND_BOTTOM",TryOnAttributeReviewTest.contract());
        first.create(user,id,j);assertThat(second.find(user,id).orElseThrow().data().references.tryOnContract()).isEqualTo(TryOnAttributeReviewTest.contract());
        jdbc.update("UPDATE image_channel_jobs SET payload_json=JSON_REMOVE(payload_json,'$.references.tryOnContract') WHERE job_id=?",id);
        var legacy=second.find(user,id).orElseThrow().data().references;
        assertThat(legacy.tryOnContract().present()).isFalse();assertThat(legacy.personVersion()).isEqualTo(2);
    }
    IsolatedMySqlTestDatabase database;JdbcTemplate jdbc;ImageChannelJournal first,second;
    String user="fixture-owner",id="a".repeat(64);
    @BeforeAll void open(){database=IsolatedMySqlTestDatabase.openFromEnvironment();jdbc=new JdbcTemplate(database.dataSource());first=new ImageChannelJournal(new ObjectMapper(),jdbc);second=new ImageChannelJournal(new ObjectMapper(),jdbc);}
    @AfterAll void close(){if(database!=null)database.close();}
    @BeforeEach void reset(){jdbc.update("DELETE FROM image_channel_jobs");jdbc.update("DELETE FROM task_events");jdbc.update("DELETE FROM async_tasks");}
    ImageChannelJournal.Job data(){var j=new ImageChannelJournal.Job();j.createdAt=System.currentTimeMillis();j.expiresAt=j.createdAt+900000;j.prompt="server owned prompt";j.inputHash="b".repeat(64);j.profile="c".repeat(64);return j;}
    @Test void anotherInstanceRestoresOwnedTaskReceiptAndExactReferenceVersions(){var j=data();j.references=new ImageRenderScope.References(user,"img_aaaaaaaaaaaa",2,"img_bbbbbbbbbbbb",4,"OUTFIT_TOP_AND_BOTTOM");first.create(user,id,j);first.update(user,id,v->{v.tt.state="RUNNING";v.tt.taskId="supplier-123";});var restored=second.find(user,id).orElseThrow();assertThat(restored.data().tt.taskId).isEqualTo("supplier-123");assertThat(restored.data().references).isEqualTo(j.references);assertThat(restored.data().references.personVersion()).isEqualTo(2);}
    @Test void foreignOwnersCannotReadOrOverwriteJob(){first.create(user,id,data());assertThat(second.find("someone-else",id)).isEmpty();assertThatThrownBy(()->second.create("someone-else",id,data())).isInstanceOf(IllegalStateException.class);assertThat(first.find(user,id)).isPresent();}
    @Test void leaseAllowsOneWorkerThenExpiresWithoutRepeatingSubmission(){first.create(user,id,data());long now=System.currentTimeMillis();assertThat(first.claim(user,id,"worker-one",now)).isTrue();assertThat(second.claim(user,id,"worker-two",now+1000)).isFalse();assertThat(second.claim(user,id,"worker-two",now+61000)).isTrue();first.release(user,id,"worker-one");assertThat(second.find(user,id).orElseThrow().leaseOwner()).isEqualTo("worker-two");}
    @Test void leaseRenewalPreservesOtherChannelsConcurrentReceipt(){first.create(user,id,data());long now=System.currentTimeMillis();first.claim(user,id,"worker",now);second.update(user,id,j->{j.kitty.receipt="kitty-request";j.kitty.httpStatus=409;});first.claim(user,id,"worker",now+10000);var row=second.find(user,id).orElseThrow();assertThat(row.data().kitty.receipt).isEqualTo("kitty-request");assertThat(row.leaseUntil()).isGreaterThan(now+60000);}
    @Test void optimisticUpdatesKeepBothConcurrentChannels()throws Exception{
        first.create(user,id,data());try(var workers=Executors.newVirtualThreadPerTaskExecutor()){
            var tt=workers.submit(()->{for(int i=0;i<20;i++)first.update(user,id,j->j.tt.elapsedMs++);});
            var kitty=workers.submit(()->{for(int i=0;i<20;i++)second.update(user,id,j->j.kitty.elapsedMs++);});tt.get();kitty.get();
        }
        var j=first.find(user,id).orElseThrow().data();assertThat(j.tt.elapsedMs).isEqualTo(20);assertThat(j.kitty.elapsedMs).isEqualTo(20);
    }
    @Test void lateSuccessCannotOverwriteTheChosenWinner(){first.create(user,id,data());first.update(user,id,"SUCCEEDED",j->{j.winner="TT";j.resultAsset="img_aaaaaaaaaaaa";j.resultVersion=1;j.review="PASS first";});second.update(user,id,"UNKNOWN",j->{j.winner="KITTY";j.resultAsset="img_bbbbbbbbbbbb";j.resultVersion=9;j.review="PASS later";j.kitty.receipt="late-receipt";});var row=first.find(user,id).orElseThrow();assertThat(row.state()).isEqualTo("SUCCEEDED");assertThat(row.data().winner).isEqualTo("TT");assertThat(row.data().resultAsset).isEqualTo("img_aaaaaaaaaaaa");assertThat(row.data().review).isEqualTo("PASS first");assertThat(row.data().kitty.receipt).isEqualTo("late-receipt");}
    @Test void restartRecoveryIncludesKnownTaskAndAnUnpublishedWinner(){var j=data();j.kind="GENERATE";j.parentTask="fixture-parent";j.tt.taskId="123";j.tt.state="RUNNING";jdbc.update("INSERT INTO async_tasks(task_id,external_user_id,task_type,status,started_at,retry_prompt) VALUES(?,?,'REVISION','UNKNOWN',NOW(),'fixture')",j.parentTask,user);first.create(user,id,j);assertThat(second.recoverable(System.currentTimeMillis(),20)).hasSize(1);
        first.update(user,id,"SUCCEEDED",v->{v.resultAsset="img_aaaaaaaaaaaa";v.resultVersion=1;v.review="PASS";});jdbc.update("UPDATE image_channel_jobs SET updated_at=TIMESTAMPADD(SECOND,-30,CURRENT_TIMESTAMP(6)) WHERE job_id=?",id);assertThat(second.recoverable(System.currentTimeMillis(),20)).hasSize(1);
        jdbc.update("UPDATE async_tasks SET status='SUCCEEDED' WHERE task_id=?",j.parentTask);assertThat(second.recoverable(System.currentTimeMillis(),20)).isEmpty();
    }
    @Test void ownedExpiryDoesNotPermitASecondWorkerToSubmit(){var j=data();j.expiresAt=System.currentTimeMillis()-1000;first.create(user,id,j);assertThat(second.claim(user,id,"worker",System.currentTimeMillis())).isFalse();}
    @Test void storedManifestContainsHashesAndReferencesWithoutInlinePixelsOrCredentials(){var j=data();first.create(user,id,j);String payload=jdbc.queryForObject("SELECT payload_json FROM image_channel_jobs WHERE job_id=?",String.class,id);assertThat(payload).contains("inputHash","profile").doesNotContain("data:image/","apiKey","Authorization","fixture-credential");}
    @Test void unknownJobsWithNoQueryableChannelDoNotBlockRecoverableJobs(){var j=data();j.kind="GENERATE";j.parentTask="unknown-parent";j.tt.state="UNKNOWN";j.kitty.state="UNKNOWN";jdbc.update("INSERT INTO async_tasks(task_id,external_user_id,task_type,status,started_at,retry_prompt) VALUES(?,?,'GENERATE','UNKNOWN',NOW(),'fixture')",j.parentTask,user);first.create(user,id,j);assertThat(second.recoverable(System.currentTimeMillis(),20)).isEmpty();assertThat(second.find(user,id).orElseThrow().data().tt.state).isEqualTo("UNKNOWN");}
}
