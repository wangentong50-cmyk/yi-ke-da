package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.model.AiImage;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class ImageInspectionServiceTest {
    @Test void backgroundInventoryPreservesBudgetFailureInsteadOfReportingUnclearPixels()throws Exception{
        var gateway=mock(ChatCompletionsVisionGateway.class);var store=new LocalImageAssetStore(tempDir);
        var source=store.saveIncoming("u","photo",PhotoColorReviewServiceTest.photo("#101010","#ffffff"),"image/png");
        when(gateway.inspectWithReferencesBounded(anyString(),any(),any())).thenThrow(new AiGatewayException(AiGatewayException.Kind.AGENT_ROUND_LIMIT));
        var inspection=new ImageInspectionService(gateway,store);
        org.assertj.core.api.Assertions.assertThatThrownBy(()->inspection.inspectGarmentInventoryStrict(source,source.contentHash(),"inventory"))
            .isInstanceOf(AiGatewayException.class).satisfies(e->assertThat(((AiGatewayException)e).kind()).isEqualTo(AiGatewayException.Kind.AGENT_ROUND_LIMIT));
    }
    @Test void suspectedFramingUsesOriginalAndActualBoundaryCropsAtHighDetail() throws Exception {
        var gateway=mock(ChatCompletionsVisionGateway.class);var store=new LocalImageAssetStore(tempDir);
        var source=store.saveIncoming("u","person",largeJpeg(),"image/jpeg");
        when(gateway.inspectWithReferencesBounded(anyString(),any(),any())).thenReturn("checked");
        var inspection=new ImageInspectionService(gateway,store);
        assertThat(inspection.inspectFramingBoundary(source,"check boundary")).isEqualTo("checked");
        @SuppressWarnings("unchecked") var sent=(ArgumentCaptor<java.util.List<AiImage>>)(ArgumentCaptor<?>)ArgumentCaptor.forClass(java.util.List.class);
        verify(gateway).inspectWithReferencesBounded(org.mockito.ArgumentMatchers.contains("局部裁剪的边缘不是原图边缘"),sent.capture(),eq(java.time.Duration.ofSeconds(30)));
        assertThat(sent.getValue()).hasSize(3).allSatisfy(i->assertThat(i.detail()).isEqualTo(AiImage.Detail.HIGH));
        assertThat(ImageIO.read(new ByteArrayInputStream(sent.getValue().get(2).bytes())).getHeight()).isLessThan(ImageIO.read(new ByteArrayInputStream(sent.getValue().getFirst().bytes())).getHeight());
    }
    @Test void initialInventoryUsesOwnedHighDetailPixelsWithBoundedSupplierTimeout()throws Exception{
        var gateway=mock(ChatCompletionsVisionGateway.class);var store=new LocalImageAssetStore(tempDir);byte[] bytes=PhotoColorReviewServiceTest.photo("#101010","#ffffff");var image=store.saveIncoming("u","shirt",bytes,"image/png");when(gateway.inspectWithReferencesBounded(anyString(),any(),any())).thenReturn("inventory");var service=new ImageInspectionService(gateway,store);
        assertThat(service.inspectGarmentInventory(image,image.contentHash(),"JSON inventory")).isEqualTo("inventory");
        @SuppressWarnings("unchecked") var sent=(ArgumentCaptor<java.util.List<AiImage>>)(ArgumentCaptor<?>)ArgumentCaptor.forClass(java.util.List.class);verify(gateway).inspectWithReferencesBounded(anyString(),sent.capture(),eq(java.time.Duration.ofSeconds(35)));assertThat(sent.getValue()).hasSize(1).allSatisfy(i->assertThat(i.detail()).isEqualTo(AiImage.Detail.HIGH));assertThat(store.readBytes(image)).containsExactly(bytes);
        assertThat(service.inspectGarmentInventory(image,"a".repeat(64),"JSON inventory")).isEqualTo(ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);verify(gateway,org.mockito.Mockito.times(1)).inspectWithReferencesBounded(anyString(),any(),any());
    }

    @Test void colorReviewSendsOriginalAndMarkedPreviewWithoutChangingOwnedPixels() throws Exception {
        var gateway=mock(ChatCompletionsVisionGateway.class);var store=new LocalImageAssetStore(tempDir);byte[] bytes=PhotoColorReviewServiceTest.photo("#80394D","#947257");var image=store.saveIncoming("u","shirt",bytes,"image/png");var g=PhotoColorReviewServiceTest.garment("RED","SOLID",PhotoColorReviewServiceTest.LEFT);
        when(gateway.inspectWithReferencesBounded(anyString(),any(),any())).thenReturn("review");var service=new ImageInspectionService(gateway,store);assertThat(service.inspectGarmentColorRegions(image,image.contentHash(),java.util.List.of(g),"review fabric")).isEqualTo("review");
        @SuppressWarnings("unchecked") var sent=(ArgumentCaptor<java.util.List<AiImage>>)(ArgumentCaptor<?>)ArgumentCaptor.forClass(java.util.List.class);verify(gateway).inspectWithReferencesBounded(anyString(),sent.capture(),eq(java.time.Duration.ofSeconds(35)));assertThat(sent.getValue()).hasSize(2).allSatisfy(i->assertThat(i.detail()).isEqualTo(AiImage.Detail.HIGH));
        var original=ImageIO.read(new ByteArrayInputStream(sent.getValue().getFirst().bytes()));var marked=ImageIO.read(new ByteArrayInputStream(sent.getValue().get(1).bytes()));assertThat(original.getRGB(13,50)).isEqualTo(0xff80394d);assertThat(marked.getRGB(13,50)).isNotEqualTo(original.getRGB(13,50));assertThat(store.readBytes(image)).containsExactly(bytes);assertThat(store.current("u").orElseThrow().assetId()).isEqualTo(image.assetId());
    }
    @Test void colorReviewRejectsFingerprintMismatchBeforeSupplierCall() throws Exception {
        var gateway=mock(ChatCompletionsVisionGateway.class);var store=new LocalImageAssetStore(tempDir);var image=store.saveIncoming("u","shirt",PhotoColorReviewServiceTest.photo("#80394D","#947257"),"image/png");var service=new ImageInspectionService(gateway,store);assertThat(service.inspectGarmentColorRegions(image,"a".repeat(64),java.util.List.of(),"review")).isEqualTo(ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);org.mockito.Mockito.verifyNoInteractions(gateway);
    }

    @TempDir
    Path tempDir;

    @Test void referenceRegionSendsOnlyUnchangedPixelsWithoutSavingANewAsset() throws Exception {
        var gateway=mock(ChatCompletionsVisionGateway.class);
        var store=new LocalImageAssetStore(tempDir);
        var source=new BufferedImage(80,100,BufferedImage.TYPE_INT_RGB);
        var graphics=source.createGraphics();graphics.setColor(Color.RED);graphics.fillRect(0,0,80,50);
        graphics.setColor(Color.BLUE);graphics.fillRect(0,50,80,50);graphics.dispose();
        var bytes=new ByteArrayOutputStream();ImageIO.write(source,"png",bytes);
        var original=store.saveIncoming("u","person",bytes.toByteArray(),"image/png");
        when(gateway.inspectWithReferences(anyString(),any())).thenReturn("PASS");
        var service=new ImageInspectionService(gateway,store);
        assertThat(service.inspectReferenceRegion(java.util.List.of(original,original),.5,1,"检查保留的下装")).isEqualTo("PASS");
        @SuppressWarnings("unchecked") var references=(ArgumentCaptor<java.util.List<AiImage>>)(ArgumentCaptor<?>)ArgumentCaptor.forClass(java.util.List.class);
        verify(gateway).inspectWithReferences(anyString(),references.capture());
        assertThat(references.getValue()).hasSize(2);
        assertThat(references.getValue()).allSatisfy(i->assertThat(i.detail()).isEqualTo(AiImage.Detail.HIGH));
        var cropped=ImageIO.read(new ByteArrayInputStream(references.getValue().getFirst().bytes()));
        assertThat(cropped.getHeight()).isEqualTo(50);assertThat(new Color(cropped.getRGB(40,25)).getBlue()).isGreaterThan(200);
        assertThat(store.current("u").orElseThrow().assetId()).isEqualTo(original.assetId());
    }

    @Test void detailedAuditsKeepReferenceOrderWhileOrdinaryPlanningKeepsLowDetail() throws Exception {
        var gateway=mock(ChatCompletionsVisionGateway.class);
        var store=new LocalImageAssetStore(tempDir);
        var first=store.saveIncoming("u","first",largeJpeg(),"image/jpeg");
        var second=store.saveIncoming("u","second",new byte[]{1,2,3},"image/png");
        when(gateway.inspectWithReferences(anyString(),any())).thenReturn("PASS");
        var service=new ImageInspectionService(gateway,store);
        service.inspectAuditReferences(java.util.List.of(first,second),"audit",ImageInspectionService.AuditScope.TARGET_GARMENT);
        service.inspectWithReferences(java.util.List.of(second,first),"plan");
        @SuppressWarnings("unchecked") var sent=(ArgumentCaptor<java.util.List<AiImage>>)(ArgumentCaptor<?>)ArgumentCaptor.forClass(java.util.List.class);
        org.mockito.Mockito.verify(gateway,org.mockito.Mockito.times(2)).inspectWithReferences(anyString(),sent.capture());
        assertThat(sent.getAllValues().get(0)).allSatisfy(i->assertThat(i.detail()).isEqualTo(AiImage.Detail.HIGH));
        assertThat(sent.getAllValues().get(0).get(1).bytes()).containsExactly(1,2,3);
        assertThat(sent.getAllValues().get(1)).allSatisfy(i->assertThat(i.detail()).isEqualTo(AiImage.Detail.LOW));
        assertThat(sent.getAllValues().get(1).get(0).bytes()).containsExactly(1,2,3);
    }

    @Test void structuredAuditComputesStatusFromPinnedChecksAndRejectsMissingOrUnknownFields() {
        var scope=ImageInspectionService.AuditScope.PRESERVED_UPPER;
        assertThat(ImageInspectionService.auditResult("{\"status\":\"FAIL\",\"checks\":{\"UPPER_GARMENTS_PRESERVED\":{\"verdict\":\"MATCH\",\"reason\":\"上衣保持\"}}}",scope)).startsWith("PASS\n");
        assertThat(ImageInspectionService.auditResult("{\"status\":\"PASS\",\"checks\":{\"UPPER_GARMENTS_PRESERVED\":{\"verdict\":\"DIFFERENT\",\"reason\":\"外套被改成蓝色\"}}}",scope)).startsWith("FAIL\n");
        assertThat(ImageInspectionService.auditResult("{\"checks\":{}}",scope)).isEqualTo(ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);
        assertThat(ImageInspectionService.auditResult("PASS\n符合",scope)).isEqualTo(ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);
        assertThat(ImageInspectionService.auditResult("{\"checks\":{\"UPPER_GARMENTS_PRESERVED\":{\"verdict\":\"NOT_VISIBLE\",\"reason\":\"看不到上衣\"}}}",scope)).isEqualTo(ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);
        assertThat(ImageInspectionService.auditResult("{\"checks\":{\"UPPER_GARMENTS_PRESERVED\":{\"verdict\":\"UNVERIFIABLE\",\"reason\":\"画面模糊\"}}}",scope)).startsWith("FAIL\n");
    }

    @Test void onlyNaturallyHiddenConstructionCanBeNotVisibleAndEachMajorTargetCheckIsRequired() {
        String good="{\"checks\":{\"CATEGORY\":{\"verdict\":\"MATCH\",\"reason\":\"短裤\"},\"MAIN_COLOR\":{\"verdict\":\"MATCH\",\"reason\":\"棕色\"},\"SILHOUETTE\":{\"verdict\":\"MATCH\",\"reason\":\"直筒\"},\"PATTERN\":{\"verdict\":\"MATCH\",\"reason\":\"纯色\"},\"VISIBLE_CONSTRUCTION\":{\"verdict\":\"NOT_VISIBLE\",\"reason\":\"腰头被外套遮挡\"}}}";
        var scope=ImageInspectionService.AuditScope.TARGET_GARMENT;
        assertThat(ImageInspectionService.auditResult(good,scope)).startsWith("PASS\n");
        assertThat(ImageInspectionService.auditResult(good.replace("\"CATEGORY\":{\"verdict\":\"MATCH\"","\"CATEGORY\":{\"verdict\":\"UNVERIFIABLE\""),scope)).startsWith("FAIL\n");
        assertThat(ImageInspectionService.auditResult(good.replace("\"NOT_VISIBLE\"","\"DIFFERENT\""),scope)).startsWith("FAIL\n");
        String failed=ImageInspectionService.auditResult(good.replace("\"NOT_VISIBLE\"","\"DIFFERENT\""),scope);
        assertThat(failed.indexOf("VISIBLE_CONSTRUCTION=DIFFERENT")).isLessThan(failed.indexOf("CATEGORY=MATCH"));
        assertThat(ImageInspectionService.auditQuestion("只替换下装",ImageInspectionService.AuditScope.PRESERVED_UPPER)).contains("UPPER_GARMENTS_PRESERVED","只替换下装","只判断键指定的范围");
    }

    @Test void selectedGarmentMayNaturallyCoverShoesButCannotHideIdentityOrReplaceVisibleShoes() {
        String body="{\"checks\":{\"FACE_HAIR\":{\"verdict\":\"MATCH\",\"reason\":\"面部发型一致\"},\"POSE_PROPORTIONS\":{\"verdict\":\"MATCH\",\"reason\":\"姿势比例一致\"},\"SHOES_ACCESSORIES\":{\"verdict\":\"NATURALLY_OCCLUDED\",\"reason\":\"所选长裤裤脚覆盖鞋部\"},\"BACKGROUND_LIGHTING\":{\"verdict\":\"MATCH\",\"reason\":\"背景光线一致\"}}}";
        var scope=ImageInspectionService.AuditScope.PERSON_SCENE;
        assertThat(ImageInspectionService.auditResult(body,scope)).startsWith("PASS\n");
        assertThat(ImageInspectionService.auditResult(body.replace("\"NATURALLY_OCCLUDED\"","\"DIFFERENT\""),scope)).startsWith("FAIL\n");
        assertThat(ImageInspectionService.auditResult(body.replace("\"FACE_HAIR\":{\"verdict\":\"MATCH\"","\"FACE_HAIR\":{\"verdict\":\"NATURALLY_OCCLUDED\""),scope)).isEqualTo(ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);
        assertThat(ImageInspectionService.auditQuestion("只换裤子",scope)).contains("可见鞋头仍须一致","图片裁断","SHOES_ACCESSORIES=[MATCH,DIFFERENT,UNVERIFIABLE,NATURALLY_OCCLUDED]");
    }

    @Test
    void scalesLargeUploadsAndRequestsLowVisionDetail() throws Exception {
        ChatCompletionsVisionGateway gateway = mock(ChatCompletionsVisionGateway.class);
        when(gateway.inspect(anyString(), any(AiImage.class))).thenReturn("ok");
        LocalImageAssetStore store = new LocalImageAssetStore(tempDir);
        ImageInspectionService service = new ImageInspectionService(gateway, store);
        LocalImageAssetStore.StoredImage image = store.saveIncoming("user", "large", largeJpeg(), "image/jpeg");

        assertThat(service.inspect(image, "describe clothing")).isEqualTo("ok");

        ArgumentCaptor<AiImage> captured = ArgumentCaptor.forClass(AiImage.class);
        verify(gateway).inspect(anyString(), captured.capture());
        AiImage sent = captured.getValue();
        BufferedImage compact = ImageIO.read(new ByteArrayInputStream(sent.bytes()));
        assertThat(sent.detail()).isEqualTo(AiImage.Detail.LOW);
        assertThat(sent.mediaType()).isEqualTo("image/jpeg");
        assertThat(Math.max(compact.getWidth(), compact.getHeight())).isLessThanOrEqualTo(1280);
    }

    @Test
    void sendsOssAssetsByShortLivedUrlInsteadOfReadingAndInliningThem() {
        ChatCompletionsVisionGateway gateway = mock(ChatCompletionsVisionGateway.class);
        OssImageAssetStore store = mock(OssImageAssetStore.class);
        LocalImageAssetStore.StoredImage image = new LocalImageAssetStore.StoredImage("img_123456789012", 1,
                Path.of("private/object.jpg"), "", null, java.time.Instant.now(), "image/jpeg", "uploaded", "");
        String signedUrl = "https://oss.example.test/private/object.jpg?signature=temporary";
        when(store.signedReadUrl(image)).thenReturn(signedUrl);
        when(gateway.inspect(anyString(), eq(signedUrl))).thenReturn("ok");

        assertThat(new ImageInspectionService(gateway, store).inspect(image, "describe clothing")).isEqualTo("ok");

        verify(gateway).inspect(anyString(), eq(signedUrl));
        verify(store, never()).readBytes(image);
    }

    @Test
    void makesVisualInspectionRejectUnsupportedGarmentInferences() {
        ChatCompletionsVisionGateway gateway = mock(ChatCompletionsVisionGateway.class);
        when(gateway.inspect(anyString(), any(AiImage.class))).thenReturn("ok");
        LocalImageAssetStore store = new LocalImageAssetStore(tempDir);
        ImageInspectionService service = new ImageInspectionService(gateway, store);
        LocalImageAssetStore.StoredImage image = store.saveIncoming("user", "shirt", new byte[] {1, 2, 3}, "image/jpeg");

        assertThat(service.inspect(image, "多描述一下这件衣服")).isEqualTo("ok");

        ArgumentCaptor<String> prompt = ArgumentCaptor.forClass(String.class);
        verify(gateway).inspect(prompt.capture(), any(AiImage.class));
        assertThat(prompt.getValue())
                .contains("只能陈述能直接从图片确认")
                .contains("面料材质")
                .contains("穿着松紧")
                .contains("仅凭这张图片无法确认")
                .contains("多描述一下这件衣服");
    }

    @Test
    void personFramingReadsExactOssPixelsAndUsesHighDetailWithoutCropping() throws Exception {
        ChatCompletionsVisionGateway gateway = mock(ChatCompletionsVisionGateway.class);
        OssImageAssetStore store = mock(OssImageAssetStore.class);
        var image = new LocalImageAssetStore.StoredImage("img_person", 1, Path.of("private/person.jpg"),
                "", null, java.time.Instant.now(), "image/jpeg", "uploaded", "");
        when(store.readBytes(image)).thenReturn(largeJpeg());
        when(gateway.inspect(anyString(), any(AiImage.class))).thenReturn("ready");

        assertThat(new ImageInspectionService(gateway, store).inspectFraming(image, "check framing")).isEqualTo("ready");

        var sent = ArgumentCaptor.forClass(AiImage.class);
        verify(gateway).inspect(anyString(), sent.capture());
        verify(store, never()).signedReadUrl(image);
        assertThat(sent.getValue().detail()).isEqualTo(AiImage.Detail.HIGH);
        var pixels = ImageIO.read(new ByteArrayInputStream(sent.getValue().bytes()));
        assertThat(pixels.getWidth()).isEqualTo(1280);
        assertThat(pixels.getHeight()).isEqualTo(853);
    }

    private static byte[] largeJpeg() throws Exception {
        BufferedImage image = new BufferedImage(2400, 1600, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(Color.LIGHT_GRAY);
            graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
            graphics.setColor(Color.DARK_GRAY);
            graphics.fillRect(700, 200, 900, 1200);
        } finally {
            graphics.dispose();
        }
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            assertThat(ImageIO.write(image, "jpg", output)).isTrue();
            return output.toByteArray();
        }
    }
}
