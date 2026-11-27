package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.domain.FashionTryOnContract;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OriginalGarmentAppearanceReviewTest {
    @TempDir Path root;
    LocalImageAssetStore images;
    LocalImageAssetStore.StoredImage original, output;
    ImageInspectionService inspection;
    OriginalGarmentAppearanceReview review;
    @BeforeEach void setup() {
        images = new LocalImageAssetStore(root);
        original = images.saveIncoming("owner", "photo", new byte[]{12, 24, 35}, "image/png");
        output = images.saveGeneratedDetached("owner", "output", new byte[]{(byte)255}, null);
        inspection = mock(ImageInspectionService.class);
        review = new OriginalGarmentAppearanceReview(images, inspection);
    }
    FashionTryOnContract.OriginalAppearance appearance() {
        return new FashionTryOnContract.OriginalAppearance("BOTTOM", original.assetId(), 1, original.contentHash(), List.of());
    }
    @Test void photographedAppearanceIsComparedDirectlyEvenWhenSemanticLabelSaysWhite() {
        when(inspection.inspectAuditReferences(anyList(), anyString(), any())).thenReturn("FAIL\nMAIN_COLOR=DIFFERENT：灰蓝变成白色");
        var garment = new FashionSelectedOutfitStore.Garment("TEMPORARY_UPLOAD", 0, "", "用户确认白色", "BOTTOM", "BOTTOM", "WHITE",
                "cutout-owner", output.assetId(), 1, new FashionSelectedOutfitStore.GarmentOrigin("ref", "session", "owner", original.assetId(), 1, original.contentHash(), output.contentHash()));
        var captured = OriginalGarmentAppearanceReview.capture("owner", List.of(garment), images);
        assertThat(review.review("owner", output, captured, false)).startsWith("FAIL").contains("灰蓝变成白色");
        verify(inspection).inspectAuditReferences(eq(List.of(output, original)), contains("原照片可见衣物"), eq(ImageInspectionService.AuditScope.TARGET_GARMENT));
        assertThat(captured.toString()).doesNotContain("WHITE", "用户确认");
    }
    @Test void naturalLightingDifferencesCanPassWithoutChangingTheSource() {
        when(inspection.inspectExtractionReferences(anyList(), anyString(), eq("BOTTOM"))).thenReturn("PASS\nMAIN_COLOR=MATCH：灰蓝色，明暗自然变化");
        assertThat(review.review("owner", output, List.of(appearance()), true)).startsWith("PASS");
        assertThat(images.readBytes(original)).containsExactly(12, 24, 35);
    }
    @Test void foreignOwnerOrChangedSourceNeverReachesVision() {
        assertThat(review.review("other", output, List.of(appearance()), false)).startsWith("FAIL");
        var wrongHash = new FashionTryOnContract.OriginalAppearance("BOTTOM", original.assetId(), 1, "0".repeat(64), List.of());
        assertThat(review.review("owner", output, List.of(wrongHash), false)).startsWith("FAIL");
        verifyNoInteractions(inspection);
    }
    @Test void visionFailureCannotTurnIntoAnAcceptedImage() {
        when(inspection.inspectAuditReferences(anyList(), anyString(), any())).thenReturn(ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);
        assertThat(review.review("owner", output, List.of(appearance()), false)).isEqualTo(ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);
    }
    @Test void legacyContractsRemainReadableAndNewSnapshotsRoundTrip() throws Exception {
        var json = new ObjectMapper();
        assertThat(json.readValue("{\"version\":1,\"garments\":[]}", FashionTryOnContract.class).originalAppearances()).isEmpty();
        var contract = FashionTryOnContract.empty().withOriginalAppearances(List.of(appearance()));
        assertThat(json.readValue(json.writeValueAsString(contract), FashionTryOnContract.class)).isEqualTo(contract);
    }
    @Test void missingProvenanceIsAnErrorInsteadOfSkippingOriginalReview() {
        var garment = new FashionSelectedOutfitStore.Garment("TEMPORARY_UPLOAD", 0, "", "pants", "BOTTOM", "BOTTOM", "WHITE", "owner", original.assetId(), 1);
        assertThatThrownBy(() -> OriginalGarmentAppearanceReview.capture("owner", List.of(garment), images)).hasMessageContaining("原照片");
    }
}
