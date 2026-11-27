package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.ai.tool.ImageTaskRunner;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TemporaryGarmentCutoutPreparationServiceTest {
    @Test void wrongSemanticColorCannotReachTheGeneratorAndRejectedPixelsNeverBecomeReady() {
        var images = new LocalImageAssetStore(tempDir);
        var source = images.saveIncoming("user-1", "upload", new byte[]{1,2,3}, "image/png");
        var references = new TemporaryGarmentReferenceStore();
        var ref = references.remember("user-1",analysis(source)).getFirst();
        var cutouts = mock(GarmentCutoutService.class);
        when(cutouts.cutout(anyString(),any(),any(),anyString())).thenReturn(GarmentCutoutService.CutoutResult.image(new byte[]{(byte)255},null));
        var review = mock(com.example.ykdsummer.ai.service.OriginalGarmentAppearanceReview.class);
        when(review.review(anyString(),any(),any(),org.mockito.ArgumentMatchers.anyBoolean())).thenReturn("FAIL\n原衣物被改成白色");
        var service = new TemporaryGarmentCutoutPreparationService(references, images, cutouts, ImageTaskRunner.inline());
        service.setAppearanceReview(review);
        assertThat(service.prepare("user-1",ref).status()).isEqualTo(TemporaryGarmentCutoutPreparationService.Status.FAILED);
        assertThat(service.readyBytes("user-1",ref)).isEmpty();
        var candidate = org.mockito.ArgumentCaptor.forClass(com.example.ykdsummer.fashion.domain.ClothingCandidate.class);
        org.mockito.Mockito.verify(cutouts,org.mockito.Mockito.times(2)).cutout(anyString(),org.mockito.ArgumentMatchers.eq(source),candidate.capture(),anyString());
        assertThat(candidate.getAllValues()).allSatisfy(c -> { assertThat(c.colorPrimary()).isEqualTo("UNKNOWN");assertThat(c.displayName()).isEqualTo("原照片中的衣物"); });
    }
    @Test void aCorrectedSecondExtractionCanPassButAuditOutageDoesNotGenerateAgain() {
        var images = new LocalImageAssetStore(tempDir);
        var source = images.saveIncoming("user-1", "upload", new byte[]{1,2,3}, "image/png");
        var refs = new TemporaryGarmentReferenceStore();var ref=refs.remember("user-1",analysis(source)).getFirst();
        var cutouts=mock(GarmentCutoutService.class);
        when(cutouts.cutout(anyString(),any(),any(),anyString())).thenReturn(GarmentCutoutService.CutoutResult.image(new byte[]{(byte)255},null),GarmentCutoutService.CutoutResult.image(new byte[]{40},null));
        var review=mock(com.example.ykdsummer.ai.service.OriginalGarmentAppearanceReview.class);
        when(review.review(anyString(),any(),any(),org.mockito.ArgumentMatchers.anyBoolean())).thenReturn("FAIL\n色相改变","PASS\n原照片外观一致");
        var service=new TemporaryGarmentCutoutPreparationService(refs,images,cutouts,ImageTaskRunner.inline());service.setAppearanceReview(review);
        assertThat(service.prepare("user-1",ref).imageBytes()).containsExactly((byte)40);
        org.mockito.Mockito.verify(cutouts,org.mockito.Mockito.times(2)).cutout(anyString(),any(),any(),anyString());
        org.mockito.Mockito.clearInvocations(cutouts);
        when(review.review(anyString(),any(),any(),org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(com.example.ykdsummer.ai.service.ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);
        var outage = new TemporaryGarmentCutoutPreparationService(refs,images,cutouts,ImageTaskRunner.inline());outage.setAppearanceReview(review);
        assertThat(outage.prepare("user-1",ref).status()).isEqualTo(TemporaryGarmentCutoutPreparationService.Status.FAILED);
        org.mockito.Mockito.verify(cutouts,org.mockito.Mockito.times(1)).cutout(anyString(),any(),any(),anyString());
    }
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"","original-garment-appearance-v1"})
    void unreviewedLegacyCacheIsNotReused(String oldPolicy) {
        var images=new LocalImageAssetStore(tempDir);var source=images.saveIncoming("user-1","upload",new byte[]{1,2,3},"image/png");
        var refs=new TemporaryGarmentReferenceStore();var ref=refs.remember("user-1",analysis(source)).getFirst();
        var old=images.saveGeneratedDetached("legacy","old",new byte[]{(byte)255},null);
        var durable=new InMemoryCutoutAssets();durable.save("user-1",new TemporaryGarmentCutoutAssetPersistence.Asset(0,ref.id(),source.assetId(),1,source.contentHash(),"legacy",old.assetId(),1,Instant.now().plusSeconds(300),oldPolicy));
        var cutouts=mock(GarmentCutoutService.class);when(cutouts.cutout(anyString(),any(),any(),anyString())).thenReturn(GarmentCutoutService.CutoutResult.image(new byte[]{40},null));
        var service=reviewed(new TemporaryGarmentCutoutPreparationService(refs,images,cutouts,ImageTaskRunner.inline()));service.setPersistence(durable);
        assertThat(service.readyBytes("user-1",ref)).isEmpty();
        assertThat(service.prepare("user-1",ref).imageBytes()).containsExactly((byte)40);
        org.mockito.Mockito.verify(cutouts).cutout(anyString(),any(),any(),anyString());
    }
    @Test void sampledPatchLocatesWholeGarmentWithoutRecoloringIt() {
        var images=new LocalImageAssetStore(tempDir);var source=images.saveIncoming("user-1","upload",new byte[]{1,2,3},"image/png");var references=new TemporaryGarmentReferenceStore();var old=references.remember("user-1",analysis(source)).getFirst();
        var reference=new TemporaryGarmentReferenceStore.Reference(old.id(),old.assetId(),old.version(),old.anchorId(),old.contentHash(),old.description(),old.category(),"CYAN",old.pattern(),old.confidence(),old.rememberedAt(),old.fit(),old.fitConfidence(),List.of(List.of(.1,.1),List.of(.4,.1),List.of(.4,.4)));
        var cutouts=mock(GarmentCutoutService.class);when(cutouts.cutout(anyString(),any(),any(),anyString())).thenReturn(GarmentCutoutService.CutoutResult.image(new byte[]{9},null));
        reviewed(new TemporaryGarmentCutoutPreparationService(references,images,cutouts,ImageTaskRunner.inline())).prepare("user-1",reference);
        org.mockito.Mockito.verify(cutouts).cutout(anyString(),any(),any(),org.mockito.ArgumentMatchers.argThat(prompt->prompt.contains("完整衣物")&&prompt.contains("不得按名称重染色")&&prompt.contains("0.1")));
    }
    private static TemporaryGarmentCutoutPreparationService reviewed(TemporaryGarmentCutoutPreparationService service) {
        var review = mock(com.example.ykdsummer.ai.service.OriginalGarmentAppearanceReview.class);
        when(review.review(anyString(), any(), any(), org.mockito.ArgumentMatchers.anyBoolean())).thenReturn("PASS");
        service.setAppearanceReview(review);
        return service;
    }

    @TempDir
    Path tempDir;

    @Test void providerFailureDoesNotQueueAgainForEveryComplementarySelection() {
        var images=new LocalImageAssetStore(tempDir);var source=images.saveIncoming("user-1","upload",new byte[]{1,2,3},"image/png");
        var references=new TemporaryGarmentReferenceStore();var reference=references.remember("user-1",analysis(source)).getFirst();
        var cutouts=mock(GarmentCutoutService.class);when(cutouts.cutout(anyString(),any(),any(),anyString())).thenReturn(GarmentCutoutService.CutoutResult.failed("provider balance unavailable"));
        var service=reviewed(new TemporaryGarmentCutoutPreparationService(references,images,cutouts,ImageTaskRunner.inline()));
        for(int i=0;i<5;i++)assertThat(service.prepare("user-1",reference).status()).isEqualTo(TemporaryGarmentCutoutPreparationService.Status.FAILED);
        assertThat(service.status("user-1",reference).orElseThrow().expired()).isFalse();assertThat(service.readyBytes("user-1",reference)).isEmpty();
        org.mockito.Mockito.verify(cutouts,org.mockito.Mockito.times(1)).cutout(anyString(),any(),any(),anyString());
        var failure=TemporaryGarmentCutoutPreparationService.Preparation.failed("retry later");assertThat(failure.deadline()).isEqualTo(failure.startedAt().plus(java.time.Duration.ofMinutes(3)));
    }

    @Test
    void repeatedSelectionOfComplementaryCandidatesSharesOnePendingAndReadyCutout() {
        var images = new LocalImageAssetStore(tempDir);
        var source = images.saveIncoming("user-1", "upload", new byte[]{1, 2, 3}, "image/png");
        var references = new TemporaryGarmentReferenceStore();
        var reference = references.remember("user-1", analysis(source)).getFirst();
        var cutouts = mock(GarmentCutoutService.class);
        when(cutouts.cutout(anyString(), any(), any(), anyString()))
                .thenReturn(GarmentCutoutService.CutoutResult.image(new byte[]{9, 8, 7}, null));
        var runner = new HoldingRunner();
        var service = reviewed(new TemporaryGarmentCutoutPreparationService(references, images, cutouts, runner));
        service.prepare("user-1", reference);
        service.prepare("user-1", reference);
        assertThat(runner.submissions).isEqualTo(1);
        runner.task.run();
        assertThat(service.prepare("user-1", reference).imageBytes()).containsExactly((byte)9, (byte)8, (byte)7);
        assertThat(service.awaitReady("user-1", reference, java.time.Duration.ZERO).status())
                .isEqualTo(TemporaryGarmentCutoutPreparationService.Status.READY);
        assertThat(runner.submissions).isEqualTo(1);
        org.mockito.Mockito.verify(cutouts, org.mockito.Mockito.times(1)).cutout(anyString(), any(), any(), anyString());
    }

    @Test
    void successfulPreparationProducesReadyBytesWithoutWardrobePersistence() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        LocalImageAssetStore.StoredImage source =
                images.saveIncoming("user-1", "upload", new byte[]{1, 2, 3}, "image/png");
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        TemporaryGarmentReferenceStore.Reference reference =
                references.remember("user-1", analysis(source)).getFirst();
        GarmentCutoutService cutouts = mock(GarmentCutoutService.class);
        when(cutouts.cutout(anyString(), any(), any(), anyString()))
                .thenReturn(GarmentCutoutService.CutoutResult.image(new byte[]{9, 8, 7}, null));

        TemporaryGarmentCutoutPreparationService service =
                reviewed(new TemporaryGarmentCutoutPreparationService(
                        references, images, cutouts, ImageTaskRunner.inline()));

        var state = service.prepare("user-1", reference);

        assertThat(state.status())
                .isEqualTo(TemporaryGarmentCutoutPreparationService.Status.READY);
        assertThat(service.readyBytes("user-1", reference)).contains(new byte[]{9, 8, 7});
        assertThat(references.selected("user-1", images)).isEmpty();
    }

    @Test
    void failedPreparationNeverExposesSourceBytesAsReady() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        LocalImageAssetStore.StoredImage source =
                images.saveIncoming("user-1", "upload", new byte[]{1, 2, 3}, "image/png");
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        TemporaryGarmentReferenceStore.Reference reference =
                references.remember("user-1", analysis(source)).getFirst();
        GarmentCutoutService cutouts = mock(GarmentCutoutService.class);
        when(cutouts.cutout(anyString(), any(), any(), anyString()))
                .thenReturn(GarmentCutoutService.CutoutResult.failed("provider timeout"));

        TemporaryGarmentCutoutPreparationService service =
                reviewed(new TemporaryGarmentCutoutPreparationService(
                        references, images, cutouts, ImageTaskRunner.inline()));

        var state = service.prepare("user-1", reference);

        assertThat(state.status())
                .isEqualTo(TemporaryGarmentCutoutPreparationService.Status.FAILED);
        assertThat(service.readyBytes("user-1", reference)).isEmpty();
    }

    @Test
    void queuedPreparationIsNotReadyUntilTheWorkerFinishes() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        LocalImageAssetStore.StoredImage source =
                images.saveIncoming("user-1", "upload", new byte[]{1, 2, 3}, "image/png");
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        TemporaryGarmentReferenceStore.Reference reference =
                references.remember("user-1", analysis(source)).getFirst();
        GarmentCutoutService cutouts = mock(GarmentCutoutService.class);
        HoldingRunner runner = new HoldingRunner();
        TemporaryGarmentCutoutPreparationService service =
                reviewed(new TemporaryGarmentCutoutPreparationService(references, images, cutouts, runner));

        var state = service.prepare("user-1", reference);

        assertThat(state.status())
                .isEqualTo(TemporaryGarmentCutoutPreparationService.Status.QUEUED);
        assertThat(service.readyBytes("user-1", reference)).isEmpty();
    }

    @Test
    void readyCutoutReloadsFromImageStoreAfterServiceRestart() {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        LocalImageAssetStore.StoredImage source = images.saveIncoming(
                "user-1", "upload", new byte[]{1, 2, 3}, "image/png");
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        var reference = references.remember("user-1", analysis(source)).getFirst();
        GarmentCutoutService cutouts = mock(GarmentCutoutService.class);
        when(cutouts.cutout(anyString(), any(), any(), anyString()))
                .thenReturn(GarmentCutoutService.CutoutResult.image(new byte[]{9, 8, 7}, null));
        InMemoryCutoutAssets durable = new InMemoryCutoutAssets();
        TemporaryGarmentCutoutPreparationService first = reviewed(new TemporaryGarmentCutoutPreparationService(
                references, images, cutouts, ImageTaskRunner.inline()));
        first.setPersistence(durable);
        assertThat(first.prepare("user-1", reference).status())
                .isEqualTo(TemporaryGarmentCutoutPreparationService.Status.READY);

        TemporaryGarmentCutoutPreparationService restarted = reviewed(new TemporaryGarmentCutoutPreparationService(
                references, images, mock(GarmentCutoutService.class), ImageTaskRunner.inline()));
        restarted.setPersistence(durable);
        assertThat(restarted.prepare("user-1", reference).imageBytes())
                .containsExactly((byte) 9, (byte) 8, (byte) 7);
        assertThat(restarted.readyBytes("user-1", reference)).contains(new byte[]{9, 8, 7});
    }

    private static TemporaryGarmentImageAnalyzer.Result analysis(
            LocalImageAssetStore.StoredImage image
    ) {
        return new TemporaryGarmentImageAnalyzer.Result(
                TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
                TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                OpaqueUserKey.from("user-1"), "turn",
                image.assetId(), image.version(), image.contentHash(), "黑色上衣",
                List.of(new TemporaryGarmentImageAnalyzer.Garment(
                        "garment-1", "TOP", "BLACK", "SOLID", "黑色上衣", "上半身",
                        new BigDecimal("0.95"))));
    }

    private static final class HoldingRunner implements ImageTaskRunner {
        int submissions;
        Runnable task;
        @Override
        public boolean submit(Runnable task) {
            submissions++;
            this.task = task;
            return true;
        }
    }

    private static final class InMemoryCutoutAssets implements TemporaryGarmentCutoutAssetPersistence {
        private final List<Asset> assets = new ArrayList<>();

        @Override
        public Optional<Asset> find(String userId, String referenceId, String sourceAssetId,
                                    int sourceVersion, String sourceHash, Instant now) {
            return assets.stream().filter(asset -> asset.referenceId().equals(referenceId)
                    && asset.sourceAssetId().equals(sourceAssetId)
                    && asset.sourceVersion() == sourceVersion
                    && asset.sourceHash().equals(sourceHash)
                    && asset.expiresAt().isAfter(now)).findFirst();
        }

        @Override public void save(String userId, Asset asset) { assets.add(asset); }
        @Override public List<Asset> expired(Instant now, int limit) { return List.of(); }
        @Override public void delete(Asset asset) { assets.remove(asset); }
    }
}
