package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TemporaryGarmentImageAnalyzerTest {
    @Test void directionIsAskedAfterOneInventoryBeforeAnyPixelReview() throws Exception {
        analyzer.setDirectionEnabled(true);var image=imageStore.saveIncoming("user-a","photo",PhotoColorReviewServiceTest.photo("#80394D","#386CC7"),"image/png");when(inspection.inspectGarmentInventory(any(),anyString(),anyString())).thenReturn(RED_SHIRT);var result=analyzer.analyze("user-a","turn","帮我搭配",image.assetId(),1);assertThat(result.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.NEEDS_DIRECTION);assertThat(result.garments()).hasSize(1);assertThat(result.garments().getFirst().evidence().confirmationFields()).isEmpty();assertThat(PhotoColorReviewService.missingRequiredReview(result)).isFalse();assertThat(result.summary()).isEqualTo(PhotoMatchingIntent.QUESTION);verify(inspection,never()).inspect(any(),anyString());verify(inspection,never()).inspectGarmentColorRegions(any(),anyString(),org.mockito.ArgumentMatchers.anyList(),anyString(),any());
    }
    @Test void requestedNewTopUsesOnlyExistingBottomEvenIfModelReturnsOtherObjects() throws Exception {
        analyzer.setDirectionEnabled(true);var image=imageStore.saveIncoming("user-a","photo",PhotoColorReviewServiceTest.photo("#80394D","#80394D"),"image/png");var response=new ObjectMapper().readTree(RED_SHIRT);var gs=(com.fasterxml.jackson.databind.node.ArrayNode)response.path("garments");var bottom=gs.get(0).deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)bottom).put("category","BOTTOM");gs.add(bottom);var bag=gs.get(0).deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)bag).put("category","BAG");gs.add(bag);
        when(inspection.inspectGarmentInventory(any(),anyString(),anyString())).thenReturn(response.toString());when(inspection.inspectGarmentColorRegions(any(),anyString(),org.mockito.ArgumentMatchers.anyList(),anyString(),any())).thenReturn(WINE_REVIEW.replace("garment-1","garment-2"));var result=analyzer.analyze("user-a","turn","配上装",image.assetId(),1);assertThat(result.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND);assertThat(result.garments()).hasSize(1);assertThat(result.garments().getFirst().category()).isEqualTo("BOTTOM");assertThat(result.garments().getFirst().color()).isEqualTo("BURGUNDY");var captured=org.mockito.ArgumentCaptor.forClass(String.class);verify(inspection).inspectGarmentInventory(any(),anyString(),captured.capture());assertThat(captured.getValue()).contains("ONLY source garment categories=BOTTOM");
    }
    @Test void missingRequestedSourceCannotSubstituteTheOtherGarment() throws Exception {
        analyzer.setDirectionEnabled(true);var image=imageStore.saveIncoming("user-a","photo",PhotoColorReviewServiceTest.photo("#80394D","#80394D"),"image/png");when(inspection.inspectGarmentInventory(any(),anyString(),anyString())).thenReturn(RED_SHIRT);var result=analyzer.analyze("user-a","turn","配上装",image.assetId(),1);assertThat(result.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.PARTIAL);assertThat(result.garments()).isEmpty();verify(inspection,never()).inspectGarmentColorRegions(any(),anyString(),org.mockito.ArgumentMatchers.anyList(),anyString(),any());
    }
    @Test void directionReusesInventoryAndReviewsOnlySelectedSource() throws Exception {
        analyzer.setDirectionEnabled(true);var image=imageStore.saveIncoming("user-a","photo",PhotoColorReviewServiceTest.photo("#80394D","#80394D"),"image/png");
        when(inspection.inspectGarmentInventory(any(),anyString(),anyString())).thenReturn(RED_SHIRT);
        when(inspection.inspectGarmentColorRegions(any(),anyString(),org.mockito.ArgumentMatchers.anyList(),anyString(),any())).thenReturn(WINE_REVIEW);
        var saved=analyzer.analyze("user-a","first","帮我搭配",image.assetId(),1);
        var resolved=analyzer.resolveDirection("user-a","next","帮我搭配一条裤子",saved);
        assertThat(resolved.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND);
        assertThat(resolved.garments().getFirst().color()).isEqualTo("BURGUNDY");
        verify(inspection,org.mockito.Mockito.times(1)).inspectGarmentInventory(any(),anyString(),anyString());
        verify(inspection,org.mockito.Mockito.times(1)).inspectGarmentColorRegions(any(),anyString(),org.mockito.ArgumentMatchers.anyList(),anyString(),any());
    }
    private static final String RED_SHIRT="""
        {"status":"GARMENTS_FOUND","summary":"红色上衣","garments":[{"category":"TOP","color":"RED","primaryColor":"RED","secondaryColors":[],"pattern":"SOLID","visibleDescription":"红色上衣","colorConfidence":0.96,"categoryConfidence":0.96,"confidence":0.96,"fit":"LOOSE","fitConfidence":0.9,"polygon":[[0.08,0.1],[0.4,0.1],[0.4,0.8],[0.08,0.8]]}]}
        """;
    private static final String WINE_REVIEW="""
        {"reviews":[{"anchorId":"garment-1","regionDecision":"VALID","regionConfidence":0.95,"representativeBase":true,"primaryColor":"BURGUNDY","secondaryColors":[],"colorDecision":"CONFIRMED","colorConfidence":0.95}]}
        """;
    @Test void uploadRunsInitialVisionPixelsAndMandatoryVisualReviewBeforeFactsAreReady() throws Exception {
        byte[] bytes=PhotoColorReviewServiceTest.photo("#80394D","#80394D");var image=imageStore.saveIncoming("user-a","shirt",bytes,"image/png");when(inspection.inspect(any(),anyString())).thenReturn(RED_SHIRT);when(inspection.inspectGarmentColorRegions(any(),anyString(),org.mockito.ArgumentMatchers.anyList(),anyString(),any())).thenReturn(WINE_REVIEW);
        var result=analyzer.analyze("user-a","turn","用这件酒红上衣搭配蓝色裤子",image.assetId(),image.version());assertThat(result.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.GARMENTS_FOUND);var g=result.garments().getFirst();assertThat(g.color()).isEqualTo("BURGUNDY");assertThat(g.evidence().visionColor()).isEqualTo("RED");assertThat(g.evidence().pixels().path("observedNearestCode").asText()).isEqualTo("BURGUNDY");verify(inspection).inspectGarmentColorRegions(any(),org.mockito.ArgumentMatchers.eq(image.contentHash()),org.mockito.ArgumentMatchers.anyList(),anyString(),any());
    }
    @Test void failedMandatoryReviewCannotReuseSuccessfulPixelCheckAsReady() throws Exception {
        byte[] bytes=PhotoColorReviewServiceTest.photo("#C93B3B","#C93B3B");var image=imageStore.saveIncoming("user-a","shirt",bytes,"image/png");when(inspection.inspect(any(),anyString())).thenReturn(RED_SHIRT);when(inspection.inspectGarmentColorRegions(any(),anyString(),org.mockito.ArgumentMatchers.anyList(),anyString(),any())).thenReturn(ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);var result=analyzer.analyze("user-a","turn","给这个上衣配裤子",image.assetId(),image.version());assertThat(result.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION);assertThat(result.garments().getFirst().evidence().confirmationFields()).containsExactly("COLOR");
    }
    @Test void lateReviewAfterPhotoOptOutIsDiscarded() throws Exception {
        byte[] bytes=PhotoColorReviewServiceTest.photo("#80394D","#80394D");var image=imageStore.saveIncoming("user-a","shirt",bytes,"image/png");var workflow=mock(PhotoRecognitionWorkflow.class);analyzer.setRecognitionWorkflow(workflow);when(workflow.active("user-a",image.assetId(),1)).thenReturn(true);when(inspection.inspect(any(),anyString())).thenReturn(RED_SHIRT);when(inspection.inspectGarmentColorRegions(any(),anyString(),org.mockito.ArgumentMatchers.anyList(),anyString(),any())).thenAnswer(invocation->{when(workflow.active("user-a",image.assetId(),1)).thenReturn(false);return WINE_REVIEW;});var result=analyzer.analyze("user-a","turn","搭配这个上衣",image.assetId(),1);assertThat(result.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.ASSET_CHANGED);assertThat(result.garments()).isEmpty();verify(workflow,never()).record(anyString(),anyString(),any());
    }
    @Test void structuredFitHasSeparateConfidenceAndLegacyDescriptionsCannotInventIt() {
        var parsed=analyzer.parse("""
                {"status":"GARMENTS_FOUND","summary":"人物衣物","garments":[
                {"category":"BOTTOM","color":"BLUE","pattern":"SOLID","visibleDescription":"宽松裤子",
                 "confidence":0.95,"fit":"LOOSE","fitConfidence":0.92},
                {"category":"TOP","color":"WHITE","pattern":"SOLID","visibleDescription":"宽松上衣","confidence":0.95}]}
                """);
        assertThat(parsed.valid()).isTrue();
        assertThat(parsed.garments().getFirst().fit()).isEqualTo("LOOSE");
        assertThat(parsed.garments().getFirst().fitConfidence()).isEqualByComparingTo("0.92");
        assertThat(parsed.garments().get(1).fit()).isEqualTo("UNKNOWN");
        assertThat(parsed.garments().get(1).fitConfidence()).isZero();
    }
    @TempDir
    Path tempDir;

    private LocalImageAssetStore imageStore;
    private ImageInspectionService inspection;
    private TemporaryGarmentImageAnalyzer analyzer;

    @BeforeEach
    void setUp() {
        imageStore = spy(new LocalImageAssetStore(tempDir));
        inspection = mock(ImageInspectionService.class);
        analyzer = new TemporaryGarmentImageAnalyzer(imageStore, inspection, new ObjectMapper());
        when(inspection.contentHash(any())).thenAnswer(invocation ->
                ((StoredImage) invocation.getArgument(0)).contentHash());
    }

    @Test void staleMetadataFingerprintCannotQualifyDifferentOriginalPixels(){
        var image=imageStore.saveIncoming("user-a","original",new byte[]{1,2,3},"image/png");org.mockito.Mockito.doReturn("a".repeat(64)).when(inspection).contentHash(any());when(inspection.inspect(any(),anyString())).thenReturn("{\"status\":\"GARMENTS_FOUND\",\"summary\":\"衣物\",\"garments\":[{\"category\":\"TOP\",\"color\":\"BLUE\",\"confidence\":1}]}");assertThat(analyzer.analyze("user-a","session","识别",image.assetId(),image.version()).status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.ASSET_CHANGED);
    }
    @Test
    void rejectsSnackImageWithoutInventingGarmentsOrWritingImageMetadata() {
        StoredImage image = imageStore.saveIncoming("user-a", "incoming", new byte[]{1, 2}, "image/png");
        String originalTags = imageStore.find("user-a", image.assetId(), image.version()).orElseThrow().tags();
        when(inspection.inspect(any(), anyString())).thenReturn("""
                {"status":"NO_CLOTHING","summary":"一包零食","garments":[]}
                """);

        var result = analyzer.analyze("user-a", "session-a", "帮我搭配一下", image.assetId(), image.version());

        assertThat(result.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.NO_CLOTHING);
        assertThat(result.garments()).isEmpty();
        assertThat(result.assetId()).isEqualTo(image.assetId());
        assertThat(result.version()).isEqualTo(image.version());
        assertThat(result.contentHash()).isEqualTo(image.contentHash());
        assertThat(result.userScope()).hasSize(64).isNotEqualTo("user-a");
        assertThat(result.turnBinding()).hasSize(64);
        assertThat(imageStore.find("user-a", image.assetId(), image.version()).orElseThrow().tags())
                .isEqualTo(originalTags);
        verify(imageStore, never()).annotate(anyString(), anyString(), anyString());
    }

    @Test
    void distinguishesUncertainImageFromAnImageWithNoClothing() {
        StoredImage image = imageStore.saveIncoming("user-a", "blurry upload", new byte[]{8, 2}, "image/png");
        when(inspection.inspect(any(), anyString())).thenReturn("""
                {"status":"UNCERTAIN","summary":"画面模糊且主体被遮挡","garments":[]}
                """);

        var result = analyzer.analyze("user-a", "session-a", "帮我搭配", image.assetId(), image.version());

        assertThat(result.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.UNCERTAIN);
        assertThat(result.garments()).isEmpty();
        assertThat(result.summary()).contains("模糊");
    }

    @Test
    void keepsOnlyASceneDescriptionForSubstantiallyCroppedGarment() {
        StoredImage image = imageStore.saveIncoming("user-a", "cropped garment", new byte[]{8, 3}, "image/png");
        when(inspection.inspect(any(), anyString())).thenReturn("""
                {"status":"PARTIAL","summary":"画面中有一条被裁切的裤子","garments":[]}
                """);

        var result = analyzer.analyze("user-a", "session-a", "帮我找搭配", image.assetId(), image.version());

        assertThat(result.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.PARTIAL);
        assertThat(result.summary()).contains("被裁切的裤子");
        assertThat(result.garments()).isEmpty();
    }

    @Test
    void rejectsUncertainClassificationThatContainsGarmentCandidates() {
        StoredImage image = imageStore.saveIncoming("user-a", "blurry upload", new byte[]{9, 2}, "image/png");
        when(inspection.inspect(any(), anyString())).thenReturn("""
                {"status":"UNCERTAIN","summary":"看不清","garments":[
                  {"category":"TOP","color":"BLUE","pattern":"UNKNOWN","confidence":0.4}]}
                """);

        var result = analyzer.analyze("user-a", "session-a", "帮我搭配", image.assetId(), image.version());

        assertThat(result.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.INVALID_RESPONSE);
        assertThat(result.garments()).isEmpty();
    }

    @Test
    void keepsWornAndMultipleGarmentsSeparateAndPreservesUnknownLowConfidenceFacts() {
        StoredImage image = imageStore.saveIncoming("user-a", "person outfit", new byte[]{3}, "image/png");
        when(inspection.inspect(any(), anyString())).thenReturn("""
                {"status":"GARMENTS_FOUND","summary":"人物穿着上衣和下装","garments":[
                  {"category":"TOP","color":"GRAY","pattern":"SOLID","visibleDescription":"灰色宽松上衣，穿着中",
                   "region":"上半身","confidence":0.91},
                  {"category":"BOTTOM","color":"unobserved","pattern":"unclear","visibleDescription":"腰部被上衣遮挡",
                   "region":"下半身","confidence":0.31}]}
                """);

        var result = analyzer.analyze("user-a", "session-a", "帮我搭配一下", image.assetId(), image.version());

        assertThat(result.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.NEEDS_CONFIRMATION);
        assertThat(result.garments()).hasSize(2);
        assertThat(result.garments().get(0).category()).isEqualTo("TOP");
        assertThat(result.garments().get(0).visibleDescription()).contains("穿着中");
        assertThat(result.garments().get(1).category()).isEqualTo("BOTTOM");
        assertThat(result.garments().get(1).color()).isEqualTo("UNKNOWN");
        assertThat(result.garments().get(1).pattern()).isEqualTo("UNKNOWN");
        assertThat(result.garments().get(1).confidence()).isEqualByComparingTo("0.31");
    }

    @Test
    void distinguishesInvalidVisionJsonAndUnavailableVision() {
        StoredImage image = imageStore.saveIncoming("user-a", "incoming", new byte[]{4}, "image/png");
        when(inspection.inspect(any(), anyString())).thenReturn("not-json");
        var invalid = analyzer.analyze("user-a", "session-a", "搭配", image.assetId(), image.version());
        assertThat(invalid.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.INVALID_RESPONSE);

        when(inspection.inspect(any(), anyString()))
                .thenReturn(ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);
        var unavailable = analyzer.analyze("user-a", "session-a", "搭配", image.assetId(), image.version());
        assertThat(unavailable.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.UNAVAILABLE);
        assertThat(unavailable.garments()).isEmpty();
    }

    @Test
    void enforcesUserAndExactVersionAndRejectsGeneratedImages() {
        StoredImage uploaded = imageStore.saveIncoming("user-a", "incoming", new byte[]{5}, "image/png");
        var foreign = analyzer.analyze("user-b", "session-b", "搭配", uploaded.assetId(), uploaded.version());
        var stale = analyzer.analyze("user-a", "session-a", "搭配", uploaded.assetId(), uploaded.version() + 1);
        StoredImage generated = new StoredImage("img_123456789012", 1, tempDir.resolve("generated.png"), "",
                null, Instant.now(), "image/png", "generated", "");
        LocalImageAssetStore store = mock(LocalImageAssetStore.class);
        when(store.find("user-a", generated.assetId(), 1)).thenReturn(java.util.Optional.of(generated));
        TemporaryGarmentImageAnalyzer generatedAnalyzer =
                new TemporaryGarmentImageAnalyzer(store, inspection, new ObjectMapper());
        var generatedResult = generatedAnalyzer.analyze(
                "user-a", "session-a", "搭配", generated.assetId(), generated.version());

        assertThat(foreign.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.ASSET_NOT_FOUND);
        assertThat(stale.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.ASSET_NOT_FOUND);
        assertThat(generatedResult.status()).isEqualTo(TemporaryGarmentImageAnalyzer.Status.NOT_UPLOADED);
        verify(inspection, never()).inspect(any(), anyString());
    }

    @Test
    void requiresAssetAndVersionTogetherAndBindsResultsToTurnRequest() {
        StoredImage image = imageStore.saveIncoming("user-a", "incoming", new byte[]{6}, "image/png");
        when(inspection.inspect(any(), anyString())).thenReturn("""
                {"status":"NO_CLOTHING","summary":"","garments":[]}
                """);

        assertThat(org.assertj.core.api.Assertions.catchThrowable(() ->
                analyzer.analyze("user-a", "session-a", "搭配", image.assetId(), null)))
                .isInstanceOf(IllegalArgumentException.class);
        var first = analyzer.analyze("user-a", "session-a", "帮我搭配", image.assetId(), image.version());
        var second = analyzer.analyze("user-a", "session-a", "只看上衣", image.assetId(), image.version());
        assertThat(first.turnBinding()).isNotEqualTo(second.turnBinding());
        assertThat(first.schemaVersion()).isEqualTo(TemporaryGarmentImageAnalyzer.SCHEMA_VERSION);
    }
}
