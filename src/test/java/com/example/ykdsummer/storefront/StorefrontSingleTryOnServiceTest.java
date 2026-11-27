package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.ai.tool.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.config.FashionTryOnProperties;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.fashion.persistence.FashionExternalSelectionRepository.Anchor;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class StorefrontSingleTryOnServiceTest {
    @Test void optionalFactsArePinnedBeforeQueueAndSharedByRendererAndExistingAudit(){
        var c=prepare("TOP");photoReady();var contracts=mock(FashionTryOnContractService.class);service.setTryOnContracts(contracts);
        var contract=new FashionTryOnContract(1,List.of(new FashionTryOnContract.Garment("TOP","catalog-image",2,
            Map.of("FIT",new FashionTryOnContract.Fact("LOOSE","CATALOG_ANNOTATION",.95)))));
        when(contracts.single("u",c)).thenReturn(contract);
        when(renderer.render(eq("u"),any(),any(),eq("TOP"),any(),eq(""),eq(contract))).thenReturn(VirtualTryOnService.TryOnResult.image(new byte[]{2},null));
        when(inspection.inspectAuditReferences(anyList(),anyString(),eq(ImageInspectionService.AuditScope.TARGET_GARMENT),eq(contract))).thenReturn("PASS\nTOP_FIT=MATCH");
        service.start("j","u");when(contracts.single("u",c)).thenReturn(FashionTryOnContract.empty());work.get().run();
        assertThat(tasks.latest("u").orElseThrow().status()).isEqualTo(ImageTaskStatusStore.Status.SUCCEEDED);
        verify(contracts,times(1)).single("u",c);
        verify(renderer).render(eq("u"),any(),any(),eq("TOP"),any(),eq(""),eq(contract));
        verify(inspection).inspectAuditReferences(anyList(),anyString(),eq(ImageInspectionService.AuditScope.TARGET_GARMENT),eq(contract));
        verify(renderer,never()).render(anyString(),any(),any(),anyString(),any(),anyString());
    }
    final FashionExternalSelectionStore selections=mock(FashionExternalSelectionStore.class);
    final FashionDatasetCandidateService catalog=mock(FashionDatasetCandidateService.class);
    final FashionPersonTemplateService templates=mock(FashionPersonTemplateService.class);
    final StorefrontPersonPhotoService photos=mock(StorefrontPersonPhotoService.class);
    final LocalImageAssetStore images=mock(LocalImageAssetStore.class);
    final VirtualTryOnService renderer=mock(VirtualTryOnService.class);
    final ImageInspectionService inspection=mock(ImageInspectionService.class);
    final ImageTaskStatusStore tasks=new ImageTaskStatusStore();
    final ImageTaskCompletionPublisher completion=mock(ImageTaskCompletionPublisher.class);
    final AtomicReference<Runnable> work=new AtomicReference<>();
    final StorefrontSingleTryOnService service=new StorefrontSingleTryOnService(selections,catalog,templates,photos,images,
        mock(ImageAssetMetadataStore.class),renderer,inspection,tasks,r->{work.set(r);return true;},completion,new FashionTryOnProperties(),mock(JdbcTemplate.class));

    @Test void unknownNativeReceiptStaysPendingAndDoesNotAskForAnotherPhoto(){
        prepare("TOP");photoReady();when(renderer.render(anyString(),any(),any(),anyString(),any(),anyString())).thenReturn(VirtualTryOnService.TryOnResult.pending("原图片任务仍在查询"));
        service.start("j","u");work.get().run();assertThat(tasks.latest("u").orElseThrow().status()).isEqualTo(ImageTaskStatusStore.Status.UNKNOWN);
        verify(completion).publish(argThat(e->e.pending()&&!e.failed()));verifyNoInteractions(inspection);verify(renderer,times(1)).render(anyString(),any(),any(),anyString(),any(),anyString());
    }
    @Test void centrallyReviewedWinnerIsNotSentForAnotherVisualReview(){
        prepare("TOP");photoReady();when(renderer.render(anyString(),any(),any(),anyString(),any(),anyString())).thenReturn(VirtualTryOnService.TryOnResult.reviewed(new byte[]{2},null,"PASS\nAll layer checks passed"));
        service.start("j","u");work.get().run();assertThat(tasks.latest("u").orElseThrow().status()).isEqualTo(ImageTaskStatusStore.Status.SUCCEEDED);verifyNoInteractions(inspection);
    }
    @Test void recoverableRendererExceptionDoesNotTurnUnknownSubmissionIntoDefiniteFailure(){
        prepare("TOP");photoReady();when(renderer.recoverableChannels()).thenReturn(true);when(renderer.render(anyString(),any(),any(),anyString(),any(),anyString())).thenThrow(new IllegalStateException("native deadline"));
        service.start("j","u");work.get().run();assertThat(tasks.latest("u").orElseThrow().status()).isEqualTo(ImageTaskStatusStore.Status.UNKNOWN);verify(completion).publish(argThat(e->e.pending()));
    }
    FashionExternalCandidate prepare(String category) {
        var c=new FashionExternalCandidate("chosen","已选单品",category,"TOP".equals(category)?"T_SHIRT":"JEANS","UNISEX","WHITE",List.of(),List.of("CASUAL"),List.of(),List.of(),
            "REGULAR","SOLID",1,"look",1,1,.8,"catalog-image",2,"image/png","","hash");
        when(selections.currentAnchor("u")).thenReturn(Optional.of(new Anchor(c.candidateCode(),"look",1,1,"hash",c.imageAssetId(),c.imageAssetVersion(),Instant.now(),Instant.now().plusSeconds(600))));
        when(catalog.findByCandidateCode("chosen")).thenReturn(Optional.of(c));return c;
    }
    LocalImageAssetStore.StoredImage asset(String id){return new LocalImageAssetStore.StoredImage(id,1,null,"","",Instant.now(),"image/png","uploaded","");}
    void photoReady() {
        var person=asset("person");var garment=asset("garment");var output=asset("output");
        when(photos.activate("j","u")).thenReturn(true);
        when(photos.current("j","u")).thenReturn(Optional.of(new StorefrontPersonPhotoStore.Photo("j","u","r","person",1,"hash","template","READY","",Instant.now().plusSeconds(600))));
        when(templates.active("u")).thenReturn(Optional.of(new FashionPersonTemplate("template",1,"",1,"person",1,"模板",null,"","",null,true,Instant.now(),Instant.now())));
        when(images.find("u","garment",1)).thenReturn(Optional.of(garment));
        when(images.find("u","person",1)).thenReturn(Optional.of(person));when(catalog.image(any())).thenReturn(Optional.of(new byte[]{1}));
        when(images.saveIncomingIdempotent(eq("u"),anyString(),any(),anyString(),anyString())).thenReturn(garment);
        when(renderer.render(eq("u"),eq(person),eq(garment),anyString(),any(),anyString())).thenReturn(VirtualTryOnService.TryOnResult.image(new byte[]{2},null));
        when(images.saveGeneratedDetached(eq("u"),anyString(),any(),any())).thenReturn(output);
        when(inspection.inspectAuditReferences(anyList(),anyString(),any())).thenReturn("PASS\n匹配");
        when(inspection.inspectAuditRegion(anyList(),anyDouble(),anyDouble(),anyString(),any())).thenReturn("PASS\n未替换衣物保持");
        when(images.find("u","output",1)).thenReturn(Optional.of(output));when(images.readBytes(output)).thenReturn(new byte[]{2});
    }
    @Test void missingPhotoPinsSingleSelectionAndWaitsWithoutGenerating() {
        prepare("TOP");var outcome=service.start("j","u");
        assertThat(outcome.transition().actionCode()).isEqualTo("TRY_ON_SINGLE");
        assertThat(outcome.transition().outfitFingerprint()).isEqualTo(service.identity("u"));
        assertThat(outcome.reply().text()).contains("只换这件","其他衣服保持","全身照").doesNotContain("正面","正脸","地面","留白");verifyNoInteractions(renderer);
    }
    @Test void topUsesExactReferencesAuditsUnchangedBottomAndReturnsCompanionAction() {
        prepare("TOP");photoReady();service.start("j","u");work.get().run();
        var task=tasks.latest("u").orElseThrow();assertThat(task.status()).isEqualTo(ImageTaskStatusStore.Status.SUCCEEDED);
        var person=assetById("person");var garment=assetById("garment");
        verify(renderer).render(eq("u"),eq(person),eq(garment),eq("TOP"),any(),eq(""));
        verify(inspection).inspectAuditRegion(anyList(),eq(.58),eq(1d),contains("原下装和鞋必须保留"),eq(ImageInspectionService.AuditScope.PRESERVED_BOTTOM));
        verify(completion).publish(argThat(e->!e.failed()&&e.assetId().equals("output")));
        assertThat(service.eventActions("u",task.taskId())).extracting(QuickAction::label).contains("帮我搭一件下装");
        service.start("j","u");verify(images,times(1)).saveGeneratedDetached(anyString(),anyString(),any(),any());
    }
    private LocalImageAssetStore.StoredImage assetById(String id){return id.equals("person")?images.find("u","person",1).orElseThrow():images.saveIncomingIdempotent("u","x",new byte[]{1},"image/png","x");}
    @Test void bottomOffersTopAndNeverCreatesOutfitBoard() {
        var c=prepare("BOTTOM");assertThat(StorefrontSingleTryOnService.afterSingle(c)).extracting(QuickAction::label).contains("帮我搭一件上衣");
        photoReady();service.start("j","u");work.get().run();verify(renderer).render(anyString(),any(),any(),eq("BOTTOM"),any(),anyString());
        verify(inspection).inspectAuditRegion(anyList(),eq(0d),eq(.60),argThat(q->q.contains("原裤子或裙子的颜色、款式和轮廓应改变，不得因此判FAIL")&&q.contains("裁剪内可能仍有被替换衣物的一部分")),eq(ImageInspectionService.AuditScope.PRESERVED_UPPER));
        verify(inspection).inspectAuditReferences(anyList(),argThat(q->q.contains("长裤换短裤")&&q.contains("FAIL必须指出具体非衣物变化")),eq(ImageInspectionService.AuditScope.PERSON_SCENE));
    }
    @Test void changedAnchorFinishesFrozenTaskWithoutSelectingItsOutput() {
        prepare("TOP");photoReady();service.start("j","u");when(selections.currentAnchor("u")).thenReturn(Optional.empty());work.get().run();
        assertThat(tasks.latest("u").orElseThrow().status()).isEqualTo(ImageTaskStatusStore.Status.SUCCEEDED);
        verify(renderer).render(eq("u"),any(),any(),eq("TOP"),any(),anyString());
        verify(completion).publish(argThat(e->!e.failed()&&e.assetId().equals("output")));
        verify(images,org.mockito.Mockito.never()).selectCurrent(anyString(),anyString(),org.mockito.ArgumentMatchers.anyInt());
    }
    @Test void failedPreservationAuditNeverSendsImageAndOffersRetry() {
        prepare("TOP");photoReady();when(inspection.inspectAuditRegion(anyList(),anyDouble(),anyDouble(),anyString(),any())).thenReturn("FAIL\n下装改变");
        service.start("j","u");work.get().run();var task=tasks.latest("u").orElseThrow();
        assertThat(task.status()).isEqualTo(ImageTaskStatusStore.Status.FAILED);
        verify(completion).publish(argThat(ImageTaskCompletionEvent::failed));
        assertThat(service.eventActions("u",task.taskId())).extracting(QuickAction::id).contains("TRY_ON_SINGLE");
    }
    @Test void unavailableAuditCannotPass() {assertThat(StorefrontSingleTryOnService.passes(ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY)).isFalse();assertThat(StorefrontSingleTryOnService.passes("PASS-looking but invalid")).isFalse();}
    @Test void unknownProviderExceptionStopsWithoutResubmission() {
        prepare("TOP");photoReady();
        when(renderer.render(anyString(),any(),any(),anyString(),any(),anyString()))
            .thenThrow(new IllegalStateException("provider timeout"))
            .thenReturn(VirtualTryOnService.TryOnResult.image(new byte[]{2},null));
        service.start("j","u");work.get().run();
        assertThat(tasks.latest("u").orElseThrow().status()).isEqualTo(ImageTaskStatusStore.Status.FAILED);
        verify(renderer,times(1)).render(eq("u"),any(),any(),eq("TOP"),any(),anyString());
        verify(completion).publish(argThat(e->e.failed()&&e.failureSummary().contains("待核实")));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"图片编辑请求超时，请稍后重试","图片提交结果待核实，暂未切换备用渠道，请勿重复提交。","备用图片渠道暂未完成，请稍后重试"})
    void noImageResultPreservesTheActualFailureAndDoesNotRestartTheProviderCycle(String reason) {
        prepare("TOP");photoReady();
        when(renderer.render(anyString(),any(),any(),anyString(),any(),anyString())).thenReturn(VirtualTryOnService.TryOnResult.failed(reason));
        service.start("j","u");work.get().run();
        assertThat(tasks.latest("u").orElseThrow().failureSummary()).isEqualTo(reason);
        verify(renderer,times(1)).render(eq("u"),any(),any(),eq("TOP"),any(),anyString());
        verify(completion).publish(argThat(e->e.failed()&&reason.equals(e.failureSummary())));
    }
    @Test void preservationAuditChecksOnlyTheUnchangedRegionAndKeepsOuterwearLayerDistinct() {
        assertThat(StorefrontSingleTryOnService.preservationQuestion("TOP")).contains("原下装必须保持","不得因原上身外套或内搭");
        assertThat(StorefrontSingleTryOnService.preservationQuestion("BOTTOM")).contains("原上身衣服（包括外套与可见内搭）必须保持");
        assertThat(StorefrontSingleTryOnService.preservationQuestion("OUTERWEAR")).contains("原内搭和下装必须保持");
    }
}
