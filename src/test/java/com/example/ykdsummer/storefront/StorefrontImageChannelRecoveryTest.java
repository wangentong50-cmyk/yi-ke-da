package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.ai.tool.*;
import com.example.ykdsummer.fashion.application.FashionPersonTemplateService;
import com.example.ykdsummer.fashion.domain.FashionPersonTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorefrontImageChannelRecoveryTest {
    @TempDir Path directory;String user="storefront:guest:fixture",id="d".repeat(64);byte[] bytes={1,2,3};
    ImageChannelJournal journal;ImageTaskStatusStore tasks;LocalImageAssetStore assets;RecoverableImageChannelService channels;
    StorefrontAsyncResultGuard guard;FashionPersonTemplateService templates;StorefrontImageChannelRecovery recovery;
    LocalImageAssetStore.StoredImage person,garment,output;ImageTaskStatusStore.ImageTask task;
    List<ImageTaskCompletionEvent> events;
    @BeforeEach void setup(){
        assets=new LocalImageAssetStore(directory);person=assets.saveIncoming(user,"fixture",bytes,"image/png");garment=assets.saveIncoming(user,"fixture",bytes,"image/png");output=assets.saveGenerated(user,"reviewed result",bytes,null);
        journal=new ImageChannelJournal(new ObjectMapper(),(org.springframework.jdbc.core.JdbcTemplate)null);tasks=new ImageTaskStatusStore();task=tasks.start(user,ImageTaskStatusStore.Operation.REVISION,"selected-outfit-tryon:fixture",garment.assetId(),1);tasks.unknown(user,task.taskId(),"waiting for supplier");
        var j=new ImageChannelJournal.Job();j.parentTask=task.taskId();j.journey="fixture-journey";j.request="fixture-request";j.createdAt=System.currentTimeMillis();j.expiresAt=j.createdAt+900000;j.references=new ImageRenderScope.References(user,person.assetId(),1,garment.assetId(),1,"OUTFIT_TOP_AND_BOTTOM");j.tt.state="RUNNING";j.tt.taskId="known-123";journal.create(user,id,j);
        journal.update(user,id,v->{v.resultAsset=output.assetId();v.resultVersion=output.version();v.review="PASS";});
        channels=mock(RecoverableImageChannelService.class);when(channels.enabled()).thenReturn(true);when(channels.resume(any(),any())).thenReturn(new RecoverableImageChannelService.Outcome(AiImageGenerationService.Result.reviewed(bytes,"PASS"),"tt-image-2"));
        guard=mock(StorefrontAsyncResultGuard.class);when(guard.allow(user,task.taskId())).thenReturn(true);when(guard.allowInFlight(user,task.taskId())).thenReturn(true);templates=mock(FashionPersonTemplateService.class);var template=mock(FashionPersonTemplate.class);when(template.sourceAssetId()).thenReturn(person.assetId());when(template.sourceAssetVersion()).thenReturn(1);when(templates.active(user)).thenReturn(Optional.of(template));
        events=new ArrayList<>();recovery=new StorefrontImageChannelRecovery(journal,channels,tasks,templates,guard,assets,events::add,ImageTaskRunner.inline());
    }
    @Test void restartedTaskReturnsReviewedImageOnce(){recovery.reconcile();recovery.reconcile();assertThat(tasks.find(user,task.taskId()).orElseThrow().status()).isEqualTo(ImageTaskStatusStore.Status.SUCCEEDED);assertThat(events).hasSize(1);assertThat(events.getFirst().assetId()).isEqualTo(output.assetId());verify(channels,times(1)).resume(any(),any());}
    @Test void unfinishedReceiptRemainsUnknownWithoutFakeFailure(){when(channels.resume(any(),any())).thenReturn(new RecoverableImageChannelService.Outcome(AiImageGenerationService.Result.pending("原任务仍在查询"),""));recovery.reconcile();assertThat(tasks.find(user,task.taskId()).orElseThrow().status()).isEqualTo(ImageTaskStatusStore.Status.UNKNOWN);assertThat(events).isEmpty();}
    @Test void explicitlyCancelledTaskStopsRecoveryBeforeAnySupplierCall(){when(guard.allowInFlight(user,task.taskId())).thenReturn(false);recovery.reconcile();verify(channels,never()).resume(any(),any());assertThat(events).isEmpty();assertThat(journal.find(user,id).orElseThrow().state()).isEqualTo("STALE");}
    @Test void changedPersonAndPlanStillDeliverOriginalResultWithoutChangingCurrentPhoto(){
        var replacement=assets.saveIncoming(user,"new current photo",new byte[]{4,5,6},"image/png");
        when(templates.active(user)).thenReturn(Optional.empty());when(guard.allow(user,task.taskId())).thenReturn(false);
        recovery.reconcile();verify(channels).resume(any(),any());assertThat(events).hasSize(1);
        assertThat(events.getFirst().assetId()).isEqualTo(output.assetId());assertThat(assets.current(user)).contains(replacement);
    }
    @Test void alreadyRunningProcessIsNotRecoveredInParallel(){when(channels.isActive(id)).thenReturn(true);recovery.reconcile();verify(channels,never()).resume(any(),any());assertThat(events).isEmpty();}
    @Test void definiteFailurePublishesOneFailureAndKeepsOriginalReferences(){when(channels.resume(any(),any())).thenReturn(new RecoverableImageChannelService.Outcome(AiImageGenerationService.Result.confirmedFailure("两个渠道已确认失败"),""));recovery.reconcile();recovery.reconcile();assertThat(events).hasSize(1);assertThat(events.getFirst().failed()).isTrue();assertThat(assets.find(user,person.assetId(),1)).isPresent();}
    @Test void localTaskFromAnotherOwnerCannotBeResumed(){var e=journal.find(user,id).orElseThrow();var foreign=new ImageChannelJournal.Entry(e.id(),"storefront:guest:other",e.state(),e.data(),e.revision(),e.leaseOwner(),e.leaseUntil());recovery.recover(foreign);verify(channels,never()).resume(any(),any());assertThat(events).isEmpty();}
    @Test void jobWithNoRecoverableReferenceDoesNotResendAnArbitraryImageEdit(){journal.update(user,id,j->j.references=null);recovery.reconcile();verify(channels,never()).resume(any(),any());assertThat(events).isEmpty();}
    @Test void expiryEndsAutomaticQueriesWithoutPretendingSupplierFailure(){journal.update(user,id,j->j.expiresAt=System.currentTimeMillis()-1);recovery.reconcile();recovery.reconcile();assertThat(journal.find(user,id).orElseThrow().state()).isEqualTo("STALE");assertThat(tasks.find(user,task.taskId()).orElseThrow().status()).isEqualTo(ImageTaskStatusStore.Status.UNKNOWN);assertThat(events).hasSize(1);assertThat(events.getFirst().pending()).isTrue();verify(channels,never()).resume(any(),any());}
}
