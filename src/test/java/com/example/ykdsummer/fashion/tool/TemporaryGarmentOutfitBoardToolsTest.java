package com.example.ykdsummer.fashion.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import com.example.ykdsummer.fashion.application.FashionDatasetCandidateService;
import com.example.ykdsummer.fashion.application.GarmentCutoutService;
import com.example.ykdsummer.fashion.application.TemporaryGarmentCutoutPreparationService;
import com.example.ykdsummer.ai.tool.ImageTaskRunner;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TemporaryGarmentOutfitBoardToolsTest {
    @TempDir
    Path tempDir;

    @Test
    void composesTheCurrentTemporaryGarmentWithTheSelectedExternalCandidate() throws Exception {
        Fixture fixture = fixture();

        String response = fixture.tools().composeTemporaryGarmentOutfitBoard(null);

        assertThat(response).contains("白底单品图", "真实图片");
        var reference = fixture.references().selected("user-1", fixture.images()).orElseThrow();
        verify(fixture.preparation()).awaitReady("user-1", reference, Duration.ofSeconds(60));
        var artifacts = fixture.artifacts().finish();
        assertThat(artifacts).hasSize(1);
        BufferedImage board = ImageIO.read(new ByteArrayInputStream(artifacts.getFirst().bytes()));
        assertThat(pixelCount(board, Color.RED)).isZero();
        assertThat(pixelCount(board, Color.BLUE)).isPositive();
        assertThat(pixelCount(board, Color.MAGENTA)).isPositive();
        assertThat(artifacts.getFirst().description()).contains("白底单品图");
    }

    @Test
    void selectsTheRequestedPendingCandidateAndComposesInOneToolCall() throws Exception {
        Fixture fixture = fixture(false);

        String response = fixture.tools().composeTemporaryGarmentOutfitBoard(1);

        assertThat(response).contains("白底单品图", "真实图片");
        assertThat(fixture.references().selectedExternalCandidate("user-1"))
                .get().extracting(TemporaryGarmentReferenceStore.ExternalCandidate::candidateCode)
                .isEqualTo("DATASET-1");
        assertThat(fixture.references().selectionState("user-1", fixture.images()))
                .isEqualTo(TemporaryGarmentReferenceStore.SelectionState.EXTERNAL_SELECTED);
        assertThat(fixture.artifacts().finish()).hasSize(1);
    }

    @Test
    void refusesToComposeWhenTheTemporaryUploadHasExpired() throws Exception {
        Fixture fixture = fixture();
        LocalImageAssetStore.StoredImage image = fixture.image();
        fixture.images().markTemporaryVersion("user-1", image,
                java.time.Instant.now().minusSeconds(1));
        fixture.images().deleteTemporaryVersion("user-1", image.assetId(), image.version(),
                java.time.Instant.now());

        String response = fixture.tools().composeTemporaryGarmentOutfitBoard(null);

        assertThat(response).contains("过期", "重新发送");
        assertThat(fixture.artifacts().finish()).isEmpty();
    }

    @Test
    void refusesToComposeWhenTheDatasetCandidateNoLongerExists() throws Exception {
        Fixture fixture = fixture();
        when(fixture.candidates().findByCandidateCode("DATASET-1")).thenReturn(Optional.empty());

        String response = fixture.tools().composeTemporaryGarmentOutfitBoard(null);

        assertThat(response).contains("外部候选图片已过期", "重新检索");
        assertThat(fixture.artifacts().finish()).isEmpty();
    }

    @Test
    void refusesToMixASelectedCandidateFromAnOlderTemporaryImage() throws Exception {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        LocalImageAssetStore.StoredImage first = images.saveIncoming("user-1", "first", png(Color.RED), "image/png");
        LocalImageAssetStore.StoredImage second = images.saveIncoming("user-1", "second", png(Color.BLUE), "image/png");
        TemporaryGarmentReferenceStore.Reference firstReference =
                references.remember("user-1", analysis(first, "first")).getFirst();
        TemporaryGarmentReferenceStore.Reference secondReference =
                references.remember("user-1", analysis(second, "second")).getFirst();
        TemporaryGarmentReferenceStore.ExternalCandidate external = externalCandidate();
        references.rememberExternalCandidates("user-1", firstReference.id(), "COMPANION",
                "BOTTOM", "找裤子", "", List.of(external));
        references.selectExternalCandidate("user-1", 1, images);
        references.rememberPendingChoice("user-1", List.of(firstReference.id(), secondReference.id()));

        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("user-1");
        FashionDatasetCandidateService candidates = mock(FashionDatasetCandidateService.class);
        FashionExternalCandidate datasetCandidate = datasetCandidate();
        when(candidates.findByCandidateCode(datasetCandidate.candidateCode()))
                .thenReturn(Optional.of(datasetCandidate));
        when(candidates.image(datasetCandidate)).thenReturn(Optional.of(png(Color.GREEN)));
        TemporaryGarmentOutfitBoardTools tools = new TemporaryGarmentOutfitBoardTools(
                references, images, candidates,
                preparation(references, images, first),
                artifacts, AiTraceLogger.disabled());

        references.selectPending("user-1", 2, images);
        assertThat(references.selected("user-1", images)).contains(secondReference);

        String response = tools.composeTemporaryGarmentOutfitBoard(null);

        assertThat(response).contains("另一张临时图片", "重新检索");
        assertThat(artifacts.finish()).isEmpty();
    }

    private Fixture fixture() throws Exception {
        return fixture(true);
    }

    private Fixture fixture(boolean selectExternalCandidate) throws Exception {
        LocalImageAssetStore images = new LocalImageAssetStore(tempDir);
        TemporaryGarmentReferenceStore references = new TemporaryGarmentReferenceStore();
        LocalImageAssetStore.StoredImage image =
                images.saveIncoming("user-1", "upload", png(Color.RED), "image/png");
        LocalImageAssetStore.StoredImage secondImage =
                images.saveIncoming("user-1", "second-upload", png(Color.YELLOW), "image/png");
        TemporaryGarmentReferenceStore.Reference reference =
                references.remember("user-1", analysis(image, "黑色上衣")).getFirst();
        TemporaryGarmentReferenceStore.Reference secondReference =
                references.remember("user-1", analysis(secondImage, "白色上衣")).getFirst();
        references.rememberPendingChoice("user-1", List.of(reference.id(), secondReference.id()));
        references.selectPending("user-1", 1, images);
        TemporaryGarmentReferenceStore.ExternalCandidate external = externalCandidate();
        references.rememberExternalCandidates("user-1", reference.id(), "COMPANION",
                "BOTTOM", "给上衣找条裤子", "", List.of(external));
        if (selectExternalCandidate) references.selectExternalCandidate("user-1", 1, images);

        FashionDatasetCandidateService candidates = mock(FashionDatasetCandidateService.class);
        FashionExternalCandidate datasetCandidate = datasetCandidate();
        when(candidates.findByCandidateCode(datasetCandidate.candidateCode()))
                .thenReturn(Optional.of(datasetCandidate));
        when(candidates.image(datasetCandidate)).thenReturn(Optional.of(png(Color.BLUE)));

        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("user-1");
        TemporaryGarmentCutoutPreparationService preparation = spy(
                preparation(references, images, image));
        TemporaryGarmentOutfitBoardTools tools = new TemporaryGarmentOutfitBoardTools(
                references, images, candidates,
                preparation,
                artifacts, AiTraceLogger.disabled());
        return new Fixture(tools, artifacts, images, image, candidates, references, preparation);
    }

    private static TemporaryGarmentCutoutPreparationService preparation(
            TemporaryGarmentReferenceStore references,
            LocalImageAssetStore images,
            LocalImageAssetStore.StoredImage source
    ) {
        GarmentCutoutService cutouts = mock(GarmentCutoutService.class);
        when(cutouts.cutout(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(GarmentCutoutService.CutoutResult.image(cutoutMarker(), null));
        TemporaryGarmentCutoutPreparationService preparation =
                new TemporaryGarmentCutoutPreparationService(
                        references, images, cutouts, ImageTaskRunner.inline());
        var inspection = mock(com.example.ykdsummer.ai.service.ImageInspectionService.class);
        when(inspection.inspectAuditReferences(org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
                .thenReturn("PASS");
        when(inspection.inspectExtractionReferences(org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any()))
                .thenReturn("PASS");
        org.springframework.test.util.ReflectionTestUtils.setField(preparation, "appearanceReview",
                new com.example.ykdsummer.ai.service.OriginalGarmentAppearanceReview(images, inspection));
        references.selected("user-1", images)
                .ifPresent(reference -> preparation.prepare("user-1", reference));
        return preparation;
    }

    private static TemporaryGarmentImageAnalyzer.Result analysis(
            LocalImageAssetStore.StoredImage image, String description
    ) {
        return new TemporaryGarmentImageAnalyzer.Result(
                TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND,
                TemporaryGarmentImageAnalyzer.SCHEMA_VERSION,
                OpaqueUserKey.from("user-1"), "turn",
                image.assetId(), image.version(), image.contentHash(), description,
                List.of(new TemporaryGarmentImageAnalyzer.Garment(
                        "garment-1", "TOP", "BLACK", "SOLID",
                        description, "上半身", new java.math.BigDecimal("0.95"))));
    }

    private static TemporaryGarmentReferenceStore.ExternalCandidate externalCandidate() {
        return new TemporaryGarmentReferenceStore.ExternalCandidate(
                "DATASET-1", "蓝色长裤", "BOTTOM", "TROUSERS",
                "dataset-1", 1, "EXACT", "ACCEPTED");
    }

    private static FashionExternalCandidate datasetCandidate() {
        return new FashionExternalCandidate(
                "DATASET-1", "蓝色长裤", "BOTTOM", "TROUSERS", "UNISEX",
                "BLUE", List.of(), List.of("CASUAL"), List.of("SUMMER"), List.of(),
                "REGULAR", "SOLID", 1, "LOOK-1", 1L, 1, 0.95,
                "dataset-1", 1, "image/png", "", "hash");
    }

    private static byte[] png(Color color) throws Exception {
        BufferedImage image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(color);
        graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
        graphics.dispose();
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", output);
            return output.toByteArray();
        }
    }

    private static long pixelCount(BufferedImage image, Color expected) {
        if (image == null) return 0;
        long count = 0;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) & 0x00ffffff) == (expected.getRGB() & 0x00ffffff)) count++;
            }
        }
        return count;
    }

    private static byte[] cutoutMarker() {
        try {
            return png(Color.MAGENTA);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private record Fixture(
            TemporaryGarmentOutfitBoardTools tools,
            ToolArtifactCollector artifacts,
            LocalImageAssetStore images,
            LocalImageAssetStore.StoredImage image,
            FashionDatasetCandidateService candidates,
            TemporaryGarmentReferenceStore references,
            TemporaryGarmentCutoutPreparationService preparation
    ) { }
}
