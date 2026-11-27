package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.ai.service.TemporaryImageBufferCleanupService;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TemporaryGarmentSelectedOutfitCoordinatorTest {
    @TempDir
    Path tempDir;

    @Test
    void restoresTheExactSelectedMixedOutfitWithoutChangingTheUsersCurrentImage() throws Exception {
        String userId = "temporary-tryon-user";
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        byte[] uploadBytes = image(Color.RED);
        var upload = images.saveIncoming(userId, "用户上传衣物", uploadBytes, "image/png");
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        List<TemporaryGarmentReferenceStore.Reference> garments = references.remember(userId,
                new TemporaryGarmentImageAnalyzer.Result(
                        TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
                        TemporaryGarmentImageAnalyzer.SCHEMA_VERSION, OpaqueUserKey.from(userId),
                        "upload-turn", upload.assetId(), upload.version(), upload.contentHash(), "衣物图片",
                        List.of(
                                new TemporaryGarmentImageAnalyzer.Garment(
                                        "top-anchor", "TOP", "RED", "SOLID", "红色上衣", "上半身", new BigDecimal("0.95")),
                                new TemporaryGarmentImageAnalyzer.Garment(
                                        "bottom-anchor", "BOTTOM", "BLACK", "SOLID", "黑色长裤", "下半身", new BigDecimal("0.91")))));
        assertThat(references.rememberPendingChoice(userId,
                garments.stream().map(TemporaryGarmentReferenceStore.Reference::id).toList())).isTrue();
        var anchor = references.selectPending(userId, 1, images).orElseThrow();
        TemporaryGarmentReferenceStore.ExternalCandidate selected = new TemporaryGarmentReferenceStore.ExternalCandidate(
                "DATASET-PANTS-7", "米色长裤", "BOTTOM", "TROUSERS", "dataset-pants", 7, "EXACT", "ACCEPTED");
        assertThat(references.rememberExternalCandidates(userId, anchor.id(), "COMPANION",
                "BOTTOM", "找一条浅色裤子", "米色", List.of(selected))).isTrue();
        String sessionId = references.currentSessionId(userId).orElseThrow();
        assertThat(references.selectExternalCandidate(userId, 1, images, sessionId)).contains(selected);

        byte[] datasetBytes = image(Color.BLUE);
        FashionExternalCandidate datasetCandidate = candidate(datasetBytes);
        FashionDatasetCandidateService candidates = mock(FashionDatasetCandidateService.class);
        when(candidates.findByCandidateCode(selected.candidateCode())).thenReturn(Optional.of(datasetCandidate));
        when(candidates.image(datasetCandidate)).thenReturn(Optional.of(datasetBytes));
        FashionSelectedOutfitStore selections = new FashionSelectedOutfitStore();
        TemporaryImageBufferCleanupService cleanup = mock(TemporaryImageBufferCleanupService.class);
        ImageAssetMetadataStore metadata = mock(ImageAssetMetadataStore.class);
        TemporaryGarmentSelectedOutfitCoordinator coordinator = new TemporaryGarmentSelectedOutfitCoordinator(
                references, images, candidates, selections, cleanup);
        coordinator.setMetadata(metadata);
        TemporaryGarmentCutoutPreparationService preparation = mock(TemporaryGarmentCutoutPreparationService.class);
        byte[] cutout = image(Color.GREEN);
        when(preparation.readyBytes(userId, anchor)).thenReturn(Optional.of(cutout));
        coordinator.setPreparation(preparation);

        TemporaryGarmentSelectedOutfitCoordinator.Prepared prepared = coordinator.prepare(userId);

        assertThat(images.current(userId)).contains(upload);
        assertThat(prepared.sessionId()).isEqualTo(sessionId);
        assertThat(selections.selected(userId)).contains(prepared.option());
        assertThat(prepared.option().garments()).extracting(FashionSelectedOutfitStore.Garment::scope)
                .containsExactly("TEMPORARY_UPLOAD", "EXTERNAL_CANDIDATE");
        var preparedGarment = prepared.option().garments().getFirst();
        assertThat(preparedGarment.assetOwner()).startsWith("temporary-cutout:");
        assertThat(preparedGarment.assetId()).isNotEqualTo(upload.assetId());
        assertThat(images.readBytes(images.find(preparedGarment.assetOwner(), preparedGarment.assetId(),
                preparedGarment.assetVersion()).orElseThrow())).containsExactly(cutout);
        var copiedCandidate = prepared.option().garments().get(1);
        assertThat(copiedCandidate.assetOwner()).startsWith("temporary-external:");
        assertThat(images.find(copiedCandidate.assetOwner(), copiedCandidate.assetId(), copiedCandidate.assetVersion()))
                .isPresent();
        assertThat(selections.current(userId)).get()
                .satisfies(current -> assertThat(current.mode()).isEqualTo("TEMPORARY_MIXED"));
        verify(metadata).record(copiedCandidate.assetOwner(), prepared.externalCandidate(), "local");
        verify(cleanup).register(copiedCandidate.assetOwner(), prepared.externalCandidate(),
                upload.createdAt().plus(TemporaryGarmentReferenceStore.RETENTION));

        long generation = selections.current(userId).orElseThrow().generation();
        TemporaryGarmentSelectedOutfitCoordinator.Prepared recovered = coordinator.prepare(userId);
        assertThat(recovered.option()).isEqualTo(prepared.option());
        assertThat(selections.current(userId).orElseThrow().generation()).isEqualTo(generation);
        when(preparation.readyBytes(userId, anchor)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> coordinator.prepare(userId)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("白底单品图尚未准备完成");
    }

    @Test
    void refusesASelectedExternalCandidateAnchoredToAnotherTemporaryGarment() throws Exception {
        String userId = "temporary-tryon-wrong-anchor";
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        var upload = images.saveIncoming(userId, "上传", image(Color.RED), "image/png");
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        var garments = references.remember(userId, new TemporaryGarmentImageAnalyzer.Result(
                TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
                TemporaryGarmentImageAnalyzer.SCHEMA_VERSION, OpaqueUserKey.from(userId), "turn",
                upload.assetId(), upload.version(), upload.contentHash(), "两件衣物",
                List.of(
                        new TemporaryGarmentImageAnalyzer.Garment(
                                "top", "TOP", "RED", "SOLID", "红上衣", "上衣", new BigDecimal("0.9")),
                        new TemporaryGarmentImageAnalyzer.Garment(
                                "bottom", "BOTTOM", "BLACK", "SOLID", "黑裤子", "下装", new BigDecimal("0.9")))));
        references.rememberPendingChoice(userId, garments.stream()
                .map(TemporaryGarmentReferenceStore.Reference::id).toList());
        var firstAnchor = references.selectPending(userId, 1, images).orElseThrow();
        var candidate = new TemporaryGarmentReferenceStore.ExternalCandidate(
                "DATASET-BOTTOM", "米色长裤", "BOTTOM", "TROUSERS", "dataset-bottom", 1, "EXACT", "ACCEPTED");
        references.rememberExternalCandidates(userId, firstAnchor.id(), "COMPANION", "BOTTOM", "裤子", "", List.of(candidate));
        references.selectExternalCandidate(userId, 1, images,
                references.currentSessionId(userId).orElseThrow()).orElseThrow();
        references.rememberPendingChoice(userId, garments.stream()
                .map(TemporaryGarmentReferenceStore.Reference::id).toList());
        references.selectPending(userId, 2, images).orElseThrow();

        TemporaryGarmentSelectedOutfitCoordinator coordinator = new TemporaryGarmentSelectedOutfitCoordinator(
                references, images, mock(FashionDatasetCandidateService.class),
                new FashionSelectedOutfitStore(), mock(TemporaryImageBufferCleanupService.class));

        assertThatThrownBy(() -> coordinator.prepare(userId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不属于当前这张");
    }

    private static FashionExternalCandidate candidate(byte[] bytes) {
        return new FashionExternalCandidate("DATASET-PANTS-7", "米色长裤", "BOTTOM", "TROUSERS",
                "UNISEX", "BEIGE", List.of(), List.of("CASUAL"), List.of(), List.of(), "STRAIGHT",
                "SOLID", 2, "LOOK-7", 7, 1, 0.94, "dataset-pants", 7, "image/png",
                "dataset/7.png", LocalImageAssetStore.sha256(bytes));
    }

    private static byte[] image(Color color) throws Exception {
        BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) image.setRGB(x, y, color.getRGB());
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }
}
