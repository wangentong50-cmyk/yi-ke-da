package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.ImageInspectionService;
import com.example.ykdsummer.ai.service.ImageTaskStatusStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.tool.ImageTaskCompletionEvent;
import com.example.ykdsummer.ai.tool.ImageTaskRunner;
import com.example.ykdsummer.fashion.config.FashionTryOnProperties;
import com.example.ykdsummer.fashion.domain.FashionPersonTemplate;
import com.example.ykdsummer.fashion.domain.FashionPersonTemplateStatus;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class FashionSelectedOutfitTryOnServiceTest {
    @Test void anOldProviderPassCannotBypassOriginalPantsAppearanceReview() {
        String user = "original-appearance-fixture";
        var images = new LocalImageAssetStore(Path.of("target", "original-appearance-tryon-" + System.nanoTime()));
        var person = images.saveIncoming(user,"original",new byte[]{1,2,3},"image/png");
        var board = images.saveGeneratedDetached(user,"board",new byte[]{4,5,6},null);
        var bottom = new FashionSelectedOutfitStore.Garment("TEMPORARY_UPLOAD",0,"","误确认白色裤子","BOTTOM","BOTTOM","WHITE","cutout", "bottom",1,
                new FashionSelectedOutfitStore.GarmentOrigin("ref","session",user,person.assetId(),1,person.contentHash(),"cutout-hash"));
        var option = new FashionSelectedOutfitStore.Option(1,List.of(option().garments().getFirst(),bottom),"retained pants + top","mixed",List.of());
        var selections = new FashionSelectedOutfitStore();selections.open(user,"original-fixture","TEMPORARY_MIXED",List.of(option));selections.select(user,1);
        var outfits = mock(FashionSelectedOutfitService.class);var templates = mock(FashionPersonTemplateService.class);
        when(templates.active(user)).thenReturn(Optional.of(template(person)));when(outfits.personImage(user,person.assetId(),1)).thenReturn(person);
        when(outfits.compose(user,option)).thenReturn(new FashionSelectedOutfitService.Board(board,new byte[]{4,5,6}));
        var renderer=mock(VirtualTryOnService.class);
        when(renderer.render(eq(user),eq(person),eq(board),anyString(),any(),anyString(),any()))
            .thenAnswer(call -> {var contract=call.<com.example.ykdsummer.fashion.domain.FashionTryOnContract>getArgument(6);assertThat(contract.originalAppearances()).hasSize(1);return VirtualTryOnService.TryOnResult.reviewed(new byte[]{9},null,"PASS\n旧审核仅对照搭配板");});
        var inspection=mock(ImageInspectionService.class);
        when(inspection.inspectAuditReferences(any(),anyString(),any())).thenReturn("FAIL\nMAIN_COLOR=DIFFERENT：原裤子被改色");
        var tasks=new ImageTaskStatusStore();var event=new AtomicReference<ImageTaskCompletionEvent>();
        var service=new FashionSelectedOutfitTryOnService(selections,outfits,templates,renderer,images,inspection,tasks,ImageTaskRunner.inline(),event::set,new FashionTryOnProperties());
        var submitted=service.submit(user);
        assertThat(tasks.find(user,submitted.task().taskId()).orElseThrow().status()).isEqualTo(ImageTaskStatusStore.Status.FAILED);
        assertThat(event.get().failed()).isTrue();assertThat(event.get().imageBytes()).isEmpty();
        verify(inspection,times(2)).inspectAuditReferences(any(),org.mockito.ArgumentMatchers.contains("原照片可见衣物"),eq(ImageInspectionService.AuditScope.TARGET_GARMENT));
    }
    @Test void freezesOptionalAttributesBeforeQueueAndUsesThemForBothRenderingAndAudit(){
        String user="contract-user";var selections=new FashionSelectedOutfitStore();var chosen=option();selections.open(user,"contract-outfit","CROSS_SOURCE",List.of(chosen));
        var outfits=mock(FashionSelectedOutfitService.class);var templates=mock(FashionPersonTemplateService.class);var renderer=mock(VirtualTryOnService.class);
        var inspection=mock(ImageInspectionService.class);var contracts=mock(FashionTryOnContractService.class);
        var images=new LocalImageAssetStore(Path.of("target","contract-outfit-test-"+System.nanoTime()));
        var person=images.saveIncoming(user,"person",new byte[]{1},"image/png");var board=images.saveIncoming(user,"board",new byte[]{2},"image/png");
        when(templates.active(user)).thenReturn(Optional.of(template(person)));when(outfits.personImage(user,person.assetId(),person.version())).thenReturn(person);
        when(outfits.compose(user,chosen)).thenReturn(new FashionSelectedOutfitService.Board(board,new byte[]{2}));
        var contract=new com.example.ykdsummer.fashion.domain.FashionTryOnContract(1,List.of(new com.example.ykdsummer.fashion.domain.FashionTryOnContract.Garment("TOP","img_product",1,
            java.util.Map.of("LENGTH",new com.example.ykdsummer.fashion.domain.FashionTryOnContract.Fact("LONG","CATALOG_ANNOTATION",.95)))));
        when(contracts.contract(user,chosen.garments())).thenReturn(contract);
        when(renderer.render(eq(user),eq(person),eq(board),eq("OUTFIT_TOP_AND_BOTTOM"),any(),eq(""),eq(contract))).thenReturn(VirtualTryOnService.TryOnResult.image(new byte[]{3},null));
        when(inspection.inspectAuditReferences(any(),anyString(),any())).thenReturn("PASS");
        when(inspection.inspectAuditReferences(any(),anyString(),eq(ImageInspectionService.AuditScope.TARGET_OUTFIT),eq(contract))).thenReturn("PASS\nTOP_LENGTH=MATCH");
        var queued=new AtomicReference<Runnable>();var tasks=new ImageTaskStatusStore();
        var service=new FashionSelectedOutfitTryOnService(selections,outfits,templates,renderer,images,inspection,tasks,r->{queued.set(r);return true;},event->{},new FashionTryOnProperties());
        service.setTryOnContracts(contracts);var submitted=service.submit(user);when(contracts.contract(user,chosen.garments())).thenReturn(com.example.ykdsummer.fashion.domain.FashionTryOnContract.empty());
        queued.get().run();assertThat(tasks.find(user,submitted.task().taskId()).orElseThrow().status()).isEqualTo(ImageTaskStatusStore.Status.SUCCEEDED);
        verify(contracts,times(1)).contract(user,chosen.garments());
        verify(renderer).render(eq(user),eq(person),eq(board),eq("OUTFIT_TOP_AND_BOTTOM"),any(),eq(""),eq(contract));
        verify(inspection).inspectAuditReferences(any(),anyString(),eq(ImageInspectionService.AuditScope.TARGET_OUTFIT),eq(contract));
    }

    @Test void oldUpperAndOuterwearOnlyBoardCannotSubmitAFullOutfitImageTask() {
        var selections=new FashionSelectedOutfitStore();var upper=option().garments().getFirst();
        var outer=new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,"jacket","牛仔夹克","OUTERWEAR","DENIM_JACKET","BLUE","library","jacket-img",1);
        selections.open("u","old-bad-pair","CROSS_SOURCE",List.of(new FashionSelectedOutfitStore.Option(1,List.of(upper,outer),"上衣+外套","test",List.of())));
        var outfits=mock(FashionSelectedOutfitService.class);var templates=mock(FashionPersonTemplateService.class);var renderer=mock(VirtualTryOnService.class);
        var tasks=new ImageTaskStatusStore();var images=mock(LocalImageAssetStore.class);
        var service=new FashionSelectedOutfitTryOnService(selections,outfits,templates,renderer,images,mock(ImageInspectionService.class),tasks,ImageTaskRunner.inline(),event->{},new FashionTryOnProperties());
        org.assertj.core.api.Assertions.assertThatThrownBy(()->service.submit("u")).isInstanceOf(IllegalStateException.class).hasMessageContaining("搭配部位不完整");
        org.mockito.Mockito.verifyNoInteractions(outfits,templates,renderer,images);
        assertThat(tasks.running("u")).isEmpty();
    }

    @Test
    void rendersTheExactSelectedOutfitAndPublishesOnlyAfterAuditPasses() {
        String userId = "wechat-user";
        FashionSelectedOutfitStore selections = new FashionSelectedOutfitStore();
        FashionSelectedOutfitStore.Option option = option();
        selections.open(userId, "recommendation-1", "CROSS_SOURCE", List.of(option));
        FashionSelectedOutfitService outfits = mock(FashionSelectedOutfitService.class);
        FashionPersonTemplateService templates = mock(FashionPersonTemplateService.class);
        VirtualTryOnService renderer = mock(VirtualTryOnService.class);
        ImageInspectionService inspection = mock(ImageInspectionService.class);
        LocalImageAssetStore images = new LocalImageAssetStore(
                Path.of("target", "test-selected-outfit-tryon-" + System.nanoTime()));
        LocalImageAssetStore.StoredImage person =
                images.saveGenerated(userId, "person", new byte[]{1, 2, 3}, null);
        LocalImageAssetStore.StoredImage board =
                images.saveGenerated(userId, "board", new byte[]{4, 5, 6}, null);
        when(templates.active(userId)).thenReturn(Optional.of(template(person)));
        when(outfits.personImage(userId, person.assetId(), person.version())).thenReturn(person);
        when(outfits.compose(userId, option))
                .thenReturn(new FashionSelectedOutfitService.Board(board, new byte[]{4, 5, 6}));
        when(renderer.render(eq(userId), eq(person), eq(board), eq("OUTFIT_TOP_AND_BOTTOM"), any()))
                .thenReturn(VirtualTryOnService.TryOnResult.image(new byte[]{9, 8, 7}, "https://result"));
        when(inspection.inspectAuditReferences(any(), anyString(), any()))
                .thenReturn("PASS\n人物和两件服装均保持一致，黑鞋来自原模板");
        ImageTaskStatusStore tasks = new ImageTaskStatusStore();
        AtomicReference<ImageTaskCompletionEvent> published = new AtomicReference<>();
        FashionSelectedOutfitTryOnService service = new FashionSelectedOutfitTryOnService(
                selections, outfits, templates, renderer, images, inspection, tasks,
                ImageTaskRunner.inline(), published::set, new FashionTryOnProperties());

        FashionSelectedOutfitTryOnService.Submission submission = service.submit(userId);

        assertThat(tasks.find(userId, submission.task().taskId())).get()
                .extracting(ImageTaskStatusStore.ImageTask::status)
                .isEqualTo(ImageTaskStatusStore.Status.SUCCEEDED);
        assertThat(service.output(userId, tasks.find(userId, submission.task().taskId()).orElseThrow()))
                .isPresent();
        assertThat(published.get()).isNotNull();
        assertThat(published.get().imageBytes()).containsExactly(9, 8, 7);
        verify(renderer).render(eq(userId), eq(person), eq(board), eq("OUTFIT_TOP_AND_BOTTOM"), any());
        var clothingPrompt = ArgumentCaptor.forClass(String.class);
        var personPrompt = ArgumentCaptor.forClass(String.class);
        var resultImage = service.output(userId, tasks.find(userId, submission.task().taskId()).orElseThrow()).orElseThrow();
        verify(inspection).inspectAuditReferences(org.mockito.ArgumentMatchers.argThat(refs -> refs.size() == 2
                && refs.get(0).assetId().equals(resultImage.assetId()) && refs.get(1).equals(board)), clothingPrompt.capture(), eq(ImageInspectionService.AuditScope.TARGET_OUTFIT));
        verify(inspection).inspectAuditReferences(org.mockito.ArgumentMatchers.argThat(refs -> refs.size() == 3
                && refs.get(0).assetId().equals(resultImage.assetId()) && refs.get(1).equals(person) && refs.get(2).equals(board)), personPrompt.capture(), eq(ImageInspectionService.AuditScope.PERSON_SCENE));
        assertThat(clothingPrompt.getValue()).contains("上衣和下装的唯一视觉真值", "必须替换上衣和下装");
        assertThat(personPrompt.getValue()).contains("不得因为上衣/下装", "不是衣物真值");

        FashionSelectedOutfitTryOnService.Submission repeated = service.submit(userId);
        assertThat(repeated.reusedExisting()).isTrue();
        assertThat(repeated.task().taskId()).isEqualTo(submission.task().taskId());
        verify(renderer).render(eq(userId), eq(person), eq(board), eq("OUTFIT_TOP_AND_BOTTOM"), any());
    }

    @Test
    void carriesRejectedAuditIntoSecondRenderAndPublishesOnlyTheCorrectedImage() {
        String userId = "audit-correction-user";
        FashionSelectedOutfitStore selections = new FashionSelectedOutfitStore();
        var selected = option();
        selections.open(userId, "audit-correction", "CROSS_SOURCE", List.of(selected));
        var outfits = mock(FashionSelectedOutfitService.class);
        var templates = mock(FashionPersonTemplateService.class);
        var renderer = mock(VirtualTryOnService.class);
        var inspection = mock(ImageInspectionService.class);
        var images = new LocalImageAssetStore(Path.of("target", "test-audit-correction-" + System.nanoTime()));
        var person = images.saveGenerated(userId, "person", new byte[]{1}, null);
        var board = images.saveGenerated(userId, "board", new byte[]{2}, null);
        when(templates.active(userId)).thenReturn(Optional.of(template(person)));
        when(outfits.personImage(userId, person.assetId(), person.version())).thenReturn(person);
        when(outfits.compose(userId, selected)).thenReturn(new FashionSelectedOutfitService.Board(board, new byte[]{2}));
        var clothingAttempts = new java.util.concurrent.atomic.AtomicInteger();
        when(inspection.inspectAuditReferences(any(), anyString(), any())).thenAnswer(call -> {
            List<LocalImageAssetStore.StoredImage> references = call.getArgument(0);
            return references.get(1).equals(board) && clothingAttempts.incrementAndGet() == 1
                    ? "FAIL\n上衣条纹方向错误，裤脚多出卡其色拼接" : "PASS\n目标匹配";
        });
        when(renderer.render(eq(userId), eq(person), eq(board), eq("OUTFIT_TOP_AND_BOTTOM"), any()))
                .thenReturn(VirtualTryOnService.TryOnResult.image(new byte[]{3}, "https://rejected"));
        AtomicReference<ImageTaskCompletionEvent> published = new AtomicReference<>();
        when(renderer.render(eq(userId), eq(person), eq(board), eq("OUTFIT_TOP_AND_BOTTOM"), any(), anyString()))
                .thenAnswer(invocation -> {
                    assertThat(published.get()).isNull();
                    return VirtualTryOnService.TryOnResult.image(new byte[]{4}, "https://corrected");
                });
        var tasks = new ImageTaskStatusStore();
        var service = new FashionSelectedOutfitTryOnService(selections, outfits, templates, renderer, images,
                inspection, tasks, ImageTaskRunner.inline(), published::set, new FashionTryOnProperties());

        var submission = service.submit(userId);

        assertThat(tasks.find(userId, submission.task().taskId()).orElseThrow().status())
                .isEqualTo(ImageTaskStatusStore.Status.SUCCEEDED);
        assertThat(published.get().imageBytes()).containsExactly(4);
        var feedback = ArgumentCaptor.forClass(String.class);
        var retryTimeout = ArgumentCaptor.forClass(Duration.class);
        verify(renderer).render(eq(userId), eq(person), eq(board), eq("OUTFIT_TOP_AND_BOTTOM"),
                retryTimeout.capture(), feedback.capture());
        assertThat(feedback.getValue()).contains("衣物审核：FAIL", "上衣条纹方向错误，裤脚多出卡其色拼接");
        assertThat(retryTimeout.getValue()).isGreaterThan(Duration.ofSeconds(149))
                .isLessThanOrEqualTo(Duration.ofSeconds(150));
    }

    @Test
    void reusesTheExactRunningTemporaryTryOnAfterSelectionStateIsRehydrated() {
        String userId = "wechat-temporary-restart";
        String recommendationId = "temporary-garment:session-123";
        LocalImageAssetStore images = new LocalImageAssetStore(
                Path.of("target", "test-selected-outfit-temporary-restart-" + System.nanoTime()));
        var original = images.saveIncoming(userId, "original shirt", new byte[]{1,2,3}, "image/png");
        FashionSelectedOutfitStore.Option option = new FashionSelectedOutfitStore.Option(1, List.of(
                new FashionSelectedOutfitStore.Garment("TEMPORARY_UPLOAD", 0, "", "白色衬衫", "TOP",
                        "SHIRT", "WHITE", userId, "uploaded-shirt", 4,
                        new FashionSelectedOutfitStore.GarmentOrigin("ref","session",userId,original.assetId(),1,original.contentHash(),"rendered-hash")),
                new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE", 0, "DATASET-001-2",
                        "黑色长裤", "BOTTOM", "PANTS", "BLACK", "temporary-external:opaque",
                        "candidate-pants", 2)
        ), "白色衬衫 + 黑色长裤", "TEMPORARY_UPLOAD+EXTERNAL_CANDIDATE",
                List.of("session=session-123", "upload=uploaded-shirt:v4", "candidate=DATASET-001-2:v2"));
        FashionSelectedOutfitStore initialSelection = new FashionSelectedOutfitStore();
        initialSelection.open(userId, recommendationId, "TEMPORARY_MIXED", List.of(option));
        initialSelection.select(userId, 1);
        FashionSelectedOutfitService outfits = mock(FashionSelectedOutfitService.class);
        FashionPersonTemplateService templates = mock(FashionPersonTemplateService.class);
        VirtualTryOnService renderer = mock(VirtualTryOnService.class);
        ImageInspectionService inspection = mock(ImageInspectionService.class);
        LocalImageAssetStore.StoredImage person = images.saveGenerated(userId, "person", new byte[]{1, 2, 3}, null);
        LocalImageAssetStore.StoredImage board = images.saveGenerated(userId, "board", new byte[]{4, 5, 6}, null);
        when(templates.active(userId)).thenReturn(Optional.of(template(person)));
        when(outfits.personImage(userId, person.assetId(), person.version())).thenReturn(person);
        when(outfits.compose(userId, option)).thenReturn(new FashionSelectedOutfitService.Board(board,
                new byte[]{4, 5, 6}));
        ImageTaskStatusStore tasks = new ImageTaskStatusStore();
        AtomicReference<Runnable> queued = new AtomicReference<>();
        AtomicReference<Integer> submissions = new AtomicReference<>(0);
        ImageTaskRunner runner = work -> {
            submissions.set(submissions.get() + 1);
            queued.set(work);
            return true;
        };
        FashionSelectedOutfitTryOnService beforeRestart = new FashionSelectedOutfitTryOnService(
                initialSelection, outfits, templates, renderer, images, inspection, tasks, runner,
                ignored -> { }, new FashionTryOnProperties());

        FashionSelectedOutfitTryOnService.Submission first = beforeRestart.submit(userId);
        assertThat(first.reusedExisting()).isFalse();
        assertThat(first.task().status()).isEqualTo(ImageTaskStatusStore.Status.RUNNING);

        FashionSelectedOutfitStore restoredSelection = new FashionSelectedOutfitStore();
        restoredSelection.open(userId, recommendationId, "TEMPORARY_MIXED", List.of(option));
        restoredSelection.select(userId, 1);
        FashionSelectedOutfitTryOnService afterRestart = new FashionSelectedOutfitTryOnService(
                restoredSelection, outfits, templates, renderer, images, inspection, tasks, runner,
                ignored -> { }, new FashionTryOnProperties());

        FashionSelectedOutfitTryOnService.Submission restored = afterRestart.submit(userId);

        assertThat(restored.reusedExisting()).isTrue();
        assertThat(restored.task().taskId()).isEqualTo(first.task().taskId());
        assertThat(submissions.get()).isEqualTo(1);
        verify(outfits, times(1)).compose(userId, option);
    }

    @Test
    void retriesAFailedSelectedOutfitWithTheSamePinnedPersonAndGarments() {
        String userId = "wechat-selected-retry";
        FashionSelectedOutfitStore selections = new FashionSelectedOutfitStore();
        FashionSelectedOutfitStore.Option option = option();
        selections.open(userId, "recommendation-retry", "PERSONAL_WARDROBE", List.of(option));
        FashionSelectedOutfitService outfits = mock(FashionSelectedOutfitService.class);
        FashionPersonTemplateService templates = mock(FashionPersonTemplateService.class);
        VirtualTryOnService renderer = mock(VirtualTryOnService.class);
        ImageInspectionService inspection = mock(ImageInspectionService.class);
        LocalImageAssetStore images = new LocalImageAssetStore(
                Path.of("target", "test-selected-outfit-retry-" + System.nanoTime()));
        LocalImageAssetStore.StoredImage person = images.saveGenerated(userId, "person", new byte[]{1, 2, 3}, null);
        LocalImageAssetStore.StoredImage board = images.saveGenerated(userId, "board", new byte[]{4, 5, 6}, null);
        when(templates.active(userId)).thenReturn(Optional.of(template(person)));
        when(outfits.personImage(userId, person.assetId(), person.version())).thenReturn(person);
        when(outfits.compose(userId, option))
                .thenReturn(new FashionSelectedOutfitService.Board(board, new byte[]{4, 5, 6}));
        when(inspection.inspect(any(), anyString())).thenReturn("无");
        when(renderer.render(eq(userId), eq(person), eq(board), eq("OUTFIT_TOP_AND_BOTTOM"), any()))
                .thenReturn(VirtualTryOnService.TryOnResult.failed("图片服务认证失败，请联系管理员"));
        ImageTaskStatusStore tasks = new ImageTaskStatusStore();
        AtomicReference<Runnable> pending = new AtomicReference<>();
        FashionSelectedOutfitTryOnService service = new FashionSelectedOutfitTryOnService(
                selections, outfits, templates, renderer, images, inspection, tasks,
                work -> {
                    pending.set(work);
                    return true;
                }, ignored -> { }, new FashionTryOnProperties());

        FashionSelectedOutfitTryOnService.Submission first = service.submit(userId);
        pending.get().run();
        assertThat(tasks.find(userId, first.task().taskId())).get()
                .extracting(ImageTaskStatusStore.ImageTask::status)
                .isEqualTo(ImageTaskStatusStore.Status.FAILED);

        FashionSelectedOutfitTryOnService.Submission retried =
                service.retryFailedCurrentTask(userId, first.task().taskId()).orElseThrow();
        assertThat(retried.reusedExisting()).isFalse();
        assertThat(retried.task().taskId()).isNotEqualTo(first.task().taskId());
        pending.get().run();

        assertThat(service.currentTask(userId)).get()
                .extracting(ImageTaskStatusStore.ImageTask::taskId)
                .isEqualTo(retried.task().taskId());
        verify(renderer, times(2)).render(eq(userId), eq(person), eq(board), eq("OUTFIT_TOP_AND_BOTTOM"), any());
    }

    @Test
    void stopsAfterOneUnknownProviderFailureAndPublishesFailureReason() {
        String userId = "wechat-provider-failure";
        FashionSelectedOutfitStore selections = new FashionSelectedOutfitStore();
        FashionSelectedOutfitStore.Option option = option();
        selections.open(userId, "recommendation-failure", "PERSONAL_WARDROBE", List.of(option));
        FashionSelectedOutfitService outfits = mock(FashionSelectedOutfitService.class);
        FashionPersonTemplateService templates = mock(FashionPersonTemplateService.class);
        VirtualTryOnService renderer = mock(VirtualTryOnService.class);
        ImageInspectionService inspection = mock(ImageInspectionService.class);
        LocalImageAssetStore images = new LocalImageAssetStore(
                Path.of("target", "test-selected-outfit-provider-failure-" + System.nanoTime()));
        LocalImageAssetStore.StoredImage person = images.saveGenerated(userId, "person", new byte[]{1, 2, 3}, null);
        LocalImageAssetStore.StoredImage board = images.saveGenerated(userId, "board", new byte[]{4, 5, 6}, null);
        when(templates.active(userId)).thenReturn(Optional.of(template(person)));
        when(outfits.personImage(userId, person.assetId(), person.version())).thenReturn(person);
        when(outfits.compose(userId, option))
                .thenReturn(new FashionSelectedOutfitService.Board(board, new byte[]{4, 5, 6}));
        when(inspection.inspect(any(), anyString())).thenReturn("无");
        when(renderer.render(eq(userId), eq(person), eq(board), eq("OUTFIT_TOP_AND_BOTTOM"), any()))
                .thenReturn(VirtualTryOnService.TryOnResult.failed("图片服务暂时不可用，请稍后重试"));
        ImageTaskStatusStore tasks = new ImageTaskStatusStore();
        AtomicReference<ImageTaskCompletionEvent> published = new AtomicReference<>();
        FashionSelectedOutfitTryOnService service = new FashionSelectedOutfitTryOnService(
                selections, outfits, templates, renderer, images, inspection, tasks,
                ImageTaskRunner.inline(), published::set, new FashionTryOnProperties());

        FashionSelectedOutfitTryOnService.Submission submission = service.submit(userId);

        assertThat(tasks.find(userId, submission.task().taskId())).get()
                .satisfies(task -> {
                    assertThat(task.status()).isEqualTo(ImageTaskStatusStore.Status.FAILED);
                    assertThat(task.failureSummary()).contains("图片服务暂时不可用");
                });
        assertThat(published.get()).isNotNull();
        assertThat(published.get().failed()).isTrue();
        verify(renderer, times(1)).render(eq(userId), eq(person), eq(board), eq("OUTFIT_TOP_AND_BOTTOM"), any());
    }

    @Test
    void unknownProviderFailureDoesNotConsumeTheNextResultOrPublishAnUnrequestedImage() {
        String userId = "wechat-provider-recovery";
        FashionSelectedOutfitStore selections = new FashionSelectedOutfitStore();
        FashionSelectedOutfitStore.Option option = option();
        selections.open(userId, "recommendation-recovery", "PERSONAL_WARDROBE", List.of(option));
        FashionSelectedOutfitService outfits = mock(FashionSelectedOutfitService.class);
        FashionPersonTemplateService templates = mock(FashionPersonTemplateService.class);
        VirtualTryOnService renderer = mock(VirtualTryOnService.class);
        ImageInspectionService inspection = mock(ImageInspectionService.class);
        LocalImageAssetStore images = new LocalImageAssetStore(
                Path.of("target", "test-selected-outfit-provider-recovery-" + System.nanoTime()));
        LocalImageAssetStore.StoredImage person = images.saveGenerated(userId, "person", new byte[]{1, 2, 3}, null);
        LocalImageAssetStore.StoredImage board = images.saveGenerated(userId, "board", new byte[]{4, 5, 6}, null);
        when(templates.active(userId)).thenReturn(Optional.of(template(person)));
        when(outfits.personImage(userId, person.assetId(), person.version())).thenReturn(person);
        when(outfits.compose(userId, option))
                .thenReturn(new FashionSelectedOutfitService.Board(board, new byte[]{4, 5, 6}));
        when(inspection.inspectAuditReferences(any(), anyString(), any()))
                .thenReturn("PASS\n人物和两件服装均保持一致");
        when(renderer.render(eq(userId), eq(person), eq(board), eq("OUTFIT_TOP_AND_BOTTOM"), any()))
                .thenReturn(VirtualTryOnService.TryOnResult.failed("图片提交结果待核实，暂未切换备用渠道，请勿重复提交。"))
                .thenReturn(VirtualTryOnService.TryOnResult.image(new byte[]{9, 8, 7}, "https://result"));
        ImageTaskStatusStore tasks = new ImageTaskStatusStore();
        AtomicReference<ImageTaskCompletionEvent> published = new AtomicReference<>();
        FashionSelectedOutfitTryOnService service = new FashionSelectedOutfitTryOnService(
                selections, outfits, templates, renderer, images, inspection, tasks,
                ImageTaskRunner.inline(), published::set, new FashionTryOnProperties());

        FashionSelectedOutfitTryOnService.Submission submission = service.submit(userId);

        assertThat(tasks.find(userId, submission.task().taskId())).get()
                .extracting(ImageTaskStatusStore.ImageTask::status)
                .isEqualTo(ImageTaskStatusStore.Status.FAILED);
        assertThat(published.get()).isNotNull();
        assertThat(published.get().failed()).isTrue();
        assertThat(published.get().failureSummary()).contains("待核实","暂未切换");
        verify(renderer, times(1)).render(eq(userId), eq(person), eq(board), eq("OUTFIT_TOP_AND_BOTTOM"), any());
    }

    @Test
    void doesNotRetryPermanentProviderFailure() {
        String userId = "wechat-provider-auth-failure";
        FashionSelectedOutfitStore selections = new FashionSelectedOutfitStore();
        FashionSelectedOutfitStore.Option option = option();
        selections.open(userId, "recommendation-auth-failure", "PERSONAL_WARDROBE", List.of(option));
        FashionSelectedOutfitService outfits = mock(FashionSelectedOutfitService.class);
        FashionPersonTemplateService templates = mock(FashionPersonTemplateService.class);
        VirtualTryOnService renderer = mock(VirtualTryOnService.class);
        ImageInspectionService inspection = mock(ImageInspectionService.class);
        LocalImageAssetStore images = new LocalImageAssetStore(
                Path.of("target", "test-selected-outfit-provider-auth-failure-" + System.nanoTime()));
        LocalImageAssetStore.StoredImage person = images.saveGenerated(userId, "person", new byte[]{1, 2, 3}, null);
        LocalImageAssetStore.StoredImage board = images.saveGenerated(userId, "board", new byte[]{4, 5, 6}, null);
        when(templates.active(userId)).thenReturn(Optional.of(template(person)));
        when(outfits.personImage(userId, person.assetId(), person.version())).thenReturn(person);
        when(outfits.compose(userId, option))
                .thenReturn(new FashionSelectedOutfitService.Board(board, new byte[]{4, 5, 6}));
        when(inspection.inspect(any(), anyString())).thenReturn("无");
        when(renderer.render(eq(userId), eq(person), eq(board), eq("OUTFIT_TOP_AND_BOTTOM"), any()))
                .thenReturn(VirtualTryOnService.TryOnResult.failed("图片服务认证失败，请联系管理员"));
        ImageTaskStatusStore tasks = new ImageTaskStatusStore();
        FashionSelectedOutfitTryOnService service = new FashionSelectedOutfitTryOnService(
                selections, outfits, templates, renderer, images, inspection, tasks,
                ImageTaskRunner.inline(), ignored -> { }, new FashionTryOnProperties());

        FashionSelectedOutfitTryOnService.Submission submission = service.submit(userId);

        assertThat(tasks.find(userId, submission.task().taskId())).get()
                .extracting(ImageTaskStatusStore.ImageTask::status)
                .isEqualTo(ImageTaskStatusStore.Status.FAILED);
        verify(renderer, times(1)).render(eq(userId), eq(person), eq(board), eq("OUTFIT_TOP_AND_BOTTOM"), any());
    }

    @Test
    void keepsHistoricalCompletionWhenTheSelectedRecommendationChangesWhileProviderIsRunning() {
        String userId = "wechat-stale-tryon";
        FashionSelectedOutfitStore selections = new FashionSelectedOutfitStore();
        FashionSelectedOutfitStore.Option option = option();
        selections.open(userId, "recommendation-stale", "PERSONAL_WARDROBE", List.of(option));
        FashionSelectedOutfitService outfits = mock(FashionSelectedOutfitService.class);
        FashionPersonTemplateService templates = mock(FashionPersonTemplateService.class);
        VirtualTryOnService renderer = mock(VirtualTryOnService.class);
        ImageInspectionService inspection = mock(ImageInspectionService.class);
        LocalImageAssetStore images = new LocalImageAssetStore(
                Path.of("target", "test-selected-outfit-tryon-stale-" + System.nanoTime()));
        LocalImageAssetStore.StoredImage person = images.saveGenerated(userId, "person", new byte[]{1, 2, 3}, null);
        LocalImageAssetStore.StoredImage board = images.saveGenerated(userId, "board", new byte[]{4, 5, 6}, null);
        when(templates.active(userId)).thenReturn(Optional.of(template(person)));
        when(outfits.personImage(userId, person.assetId(), person.version())).thenReturn(person);
        when(outfits.compose(userId, option))
                .thenReturn(new FashionSelectedOutfitService.Board(board, new byte[]{4, 5, 6}));
        when(inspection.inspect(any(), anyString())).thenReturn("无");
        when(renderer.render(eq(userId), eq(person), eq(board), eq("OUTFIT_TOP_AND_BOTTOM"), any()))
                .thenAnswer(invocation -> {
                    selections.open(userId, "recommendation-new", "PERSONAL_WARDROBE", List.of(option));
                    return VirtualTryOnService.TryOnResult.reviewed(new byte[]{9, 8, 7}, "https://stale-result", "PASS\nAll frozen references checked");
                });
        ImageTaskStatusStore tasks = new ImageTaskStatusStore();
        AtomicReference<Runnable> pending = new AtomicReference<>();
        AtomicReference<ImageTaskCompletionEvent> published = new AtomicReference<>();
        ImageTaskRunner runner = task -> {
            pending.set(task);
            return true;
        };
        FashionSelectedOutfitTryOnService service = new FashionSelectedOutfitTryOnService(
                selections, outfits, templates, renderer, images, inspection, tasks, runner,
                published::set, new FashionTryOnProperties());

        FashionSelectedOutfitTryOnService.Submission submission = service.submit(userId);
        pending.get().run();

        assertThat(tasks.find(userId, submission.task().taskId())).get().satisfies(task -> {
            assertThat(task.status()).isEqualTo(ImageTaskStatusStore.Status.SUCCEEDED);
            assertThat(task.resultAssetId()).isNotBlank();
        });
        assertThat(published.get()).isNotNull();
        assertThat(published.get().failed()).isFalse();
        assertThat(selections.current(userId).orElseThrow().recommendationId()).isEqualTo("recommendation-new");
        assertThat(images.current(userId)).get().isEqualTo(board);
        verify(renderer).render(eq(userId), eq(person), eq(board), eq("OUTFIT_TOP_AND_BOTTOM"), any());
        verify(inspection, org.mockito.Mockito.never()).inspectAuditReferences(any(), anyString(), any());
    }

    private static FashionPersonTemplate template(LocalImageAssetStore.StoredImage image) {
        Instant now = Instant.now();
        return new FashionPersonTemplate(
                "template-1", 1122, "instance", 1, image.assetId(), image.version(),
                "正脸全身照", FashionPersonTemplateStatus.READY, "可用", "",
                BigDecimal.ONE, true, now, now);
    }

    private static FashionSelectedOutfitStore.Option option() {
        return new FashionSelectedOutfitStore.Option(1, List.of(
                new FashionSelectedOutfitStore.Garment(
                        "PERSONAL_WARDROBE", 61, "", "灰色短袖", "TOP",
                        "T_SHIRT", "GRAY", "wechat-user", "top", 1),
                new FashionSelectedOutfitStore.Garment(
                        "EXTERNAL_CANDIDATE", 0, "DATASET-001-2", "黑色直筒裤", "BOTTOM",
                        "STRAIGHT_PANTS", "BLACK", "fashion-reference-library", "bottom", 1)
        ), "灰色短袖 + 黑色直筒裤", "SEMANTIC_VECTOR", List.of("向量召回"));
    }
}
