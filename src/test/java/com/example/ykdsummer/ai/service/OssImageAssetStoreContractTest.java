package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.aliyun.oss.OSS;
import com.aliyun.oss.model.ObjectMetadata;
import com.example.ykdsummer.ai.config.OssImageProperties;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.net.URL;
import java.nio.file.Files;
import java.time.Instant;
import java.util.Map;
import java.util.Properties;
import java.util.Base64;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;

/** 验证生产仓库只调用 OSS 模拟对象，不写本机 .ai-assets/images。 */
class OssImageAssetStoreContractTest {

    @Test
    void writesImageMetadataAndPointerToOssAndUsesShortReadUrl() throws Exception {
        OssImageProperties properties = new OssImageProperties();
        properties.setEndpoint("https://oss.example.invalid");
        properties.setAccessKeyId("test-id");
        properties.setAccessKeySecret("test-secret");
        properties.setBucketName("test-bucket");
        properties.setPrefix("bot/images");
        OSS oss = mock(OSS.class);
        when(oss.generatePresignedUrl(eq("test-bucket"), contains("/v1.png"), any()))
                .thenReturn(new URL("https://signed.example/image.png"));
        OssImageAssetStore store = new OssImageAssetStore(properties, oss);

        var image = store.saveGenerated("wechat-user", "一只猫", new byte[]{1, 2, 3}, null);

        assertThat(image.file().toString().replace('\\', '/')).startsWith("bot/images/").endsWith("/v1.png");
        assertThat(store.current("wechat-user")).contains(image);
        assertThat(store.signedReadUrl(image)).isEqualTo("https://signed.example/image.png");
        verify(oss).putObject(eq("test-bucket"), contains("/v1.png"), any(InputStream.class), any(ObjectMetadata.class));
        verify(oss).putObject(eq("test-bucket"), contains("metadata.properties"), any(InputStream.class), any(ObjectMetadata.class));
        verify(oss).putObject(eq("test-bucket"), contains("current-image.properties"), any(InputStream.class), any(ObjectMetadata.class));
    }

    @Test
    void selectsAnAlreadyLoadedOssImageWithoutWritingALocalPointer() throws Exception {
        OssImageProperties properties = new OssImageProperties();
        properties.setEndpoint("https://oss.example.invalid");
        properties.setAccessKeyId("test-id");
        properties.setAccessKeySecret("test-secret");
        properties.setBucketName("test-bucket");
        OSS oss = mock(OSS.class);
        OssImageAssetStore store = new OssImageAssetStore(properties, oss);
        var image = store.saveGenerated("wechat-user", "一只猫", new byte[]{1}, null);

        assertThat(store.selectCurrent("wechat-user", image.assetId(), image.version())).contains(image);
        assertThat(store.current("wechat-user")).contains(image);
        verify(oss, times(2)).putObject(eq("test-bucket"), contains("current-image.properties"), any(InputStream.class), any(ObjectMetadata.class));
    }

    @Test
    void readsImagesWrittenUnderTheLegacyShortUserNamespace() throws Exception {
        OssImageProperties properties = new OssImageProperties();
        properties.setEndpoint("https://oss.example.invalid");
        properties.setAccessKeyId("test-id");
        properties.setAccessKeySecret("test-secret");
        properties.setBucketName("test-bucket");
        properties.setPrefix("bot/images");
        OSS oss = mock(OSS.class);
        String assetId = "img_legacy123456";
        String legacyPrefix = "bot/images/" + Integer.toHexString("wechat-user".hashCode());
        String metadataKey = legacyPrefix + "/" + assetId + "/metadata.properties";
        Properties index = new Properties();
        index.setProperty("assetId", assetId);
        index.setProperty("mediaType", "image/png");
        index.setProperty("latestVersion", "1");
        index.setProperty("v1.key", legacyPrefix + "/" + assetId + "/v1.png");
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            index.store(bytes, "legacy");
            com.aliyun.oss.model.OSSObject object = new com.aliyun.oss.model.OSSObject();
            object.setObjectContent(new java.io.ByteArrayInputStream(bytes.toByteArray()));
            when(oss.doesObjectExist("test-bucket", metadataKey)).thenReturn(true);
            when(oss.getObject("test-bucket", metadataKey)).thenReturn(object);

            OssImageAssetStore store = new OssImageAssetStore(properties, oss);

            assertThat(store.find("wechat-user", assetId, 1)).isPresent()
                    .get().extracting(LocalImageAssetStore.StoredImage::file)
                    .asString().contains(legacyPrefix.replace("/", java.io.File.separator), assetId, "v1.png");
        }
    }

    @Test
    void recentIncludesLegacyNamespaceUploadsForTemporaryBatchRecovery() throws Exception {
        OssImageProperties properties = new OssImageProperties();
        properties.setEndpoint("https://oss.example.invalid");
        properties.setAccessKeyId("test-id");
        properties.setAccessKeySecret("test-secret");
        properties.setBucketName("test-bucket");
        properties.setPrefix("bot/images");
        Map<String, byte[]> objects = new ConcurrentHashMap<>();
        OSS oss = mockInMemoryOss(objects);
        String userId = "managed:instance-a:wechat-user";
        String assetId = "img_legacy123456";
        String legacyPrefix = "bot/images/" + Integer.toHexString(userId.hashCode());
        String metadataKey = legacyPrefix + "/" + assetId + "/metadata.properties";
        Instant uploadedAt = Instant.now().minusSeconds(30);
        Properties index = new Properties();
        index.setProperty("assetId", assetId);
        index.setProperty("mediaType", "image/png");
        index.setProperty("source", "uploaded");
        index.setProperty("latestVersion", "1");
        index.setProperty("v1.key", legacyPrefix + "/" + assetId + "/v1.png");
        index.setProperty("v1.source", "uploaded");
        index.setProperty("v1.createdAt", uploadedAt.toString());
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            index.store(bytes, "legacy uploaded image");
            objects.put(metadataKey, bytes.toByteArray());
            objects.put(legacyPrefix + "/" + assetId + "/v1.png", new byte[]{1, 2, 3});
        }

        OssImageAssetStore store = new OssImageAssetStore(properties, oss);

        assertThat(store.recent(userId, 500))
                .singleElement()
                .satisfies(image -> {
                    assertThat(image.assetId()).isEqualTo(assetId);
                    assertThat(image.source()).isEqualTo("uploaded");
                    assertThat(image.createdAt()).isEqualTo(uploadedAt);
                });
    }

    @Test
    void fallsBackToLocalAssetsAndDataUrlWhenOssIsNotConfigured() throws Exception {
        OssImageProperties properties = new OssImageProperties();
        OssImageAssetStore store = new OssImageAssetStore(properties, null,
                Files.createTempDirectory("oss-local-fallback"));
        byte[] png = {9, 8, 7};

        var image = store.saveGenerated("wechat-user", "一只小狗", png, null);
        String reference = store.signedReadUrl(image);

        assertThat(store.current("wechat-user")).contains(image);
        assertThat(store.readBytes(image)).containsExactly(png);
        assertThat(reference).startsWith("data:image/png;base64,");
        assertThat(Base64.getDecoder().decode(reference.substring(reference.indexOf(',') + 1)))
                .containsExactly(png);
    }

    @Test
    void recentReadsEveryPageBeforeApplyingTheRequestedLimit() throws Exception {
        OssImageProperties properties = new OssImageProperties();
        properties.setEndpoint("https://oss.example.invalid");
        properties.setAccessKeyId("test-id");
        properties.setAccessKeySecret("test-secret");
        properties.setBucketName("test-bucket");
        Map<String, byte[]> objects = new ConcurrentHashMap<>();
        OSS oss = mockInMemoryOss(objects);
        var store = new OssImageAssetStore(properties, oss);
        var saved = new java.util.ArrayList<LocalImageAssetStore.StoredImage>();
        for (int i = 0; i < 8; i++) saved.add(store.saveIncoming("u", "photo " + i, new byte[]{(byte) i}, "image/png"));
        var all = store.recent("u", 500);
        assertThat(all).hasSize(8).containsExactlyInAnyOrderElementsOf(saved);
        assertThat(store.recent("u", 1)).containsExactly(all.getFirst());
        assertThat(all).isSortedAccordingTo(java.util.Comparator.comparing(LocalImageAssetStore.StoredImage::createdAt).reversed());
        verify(oss, org.mockito.Mockito.atLeastOnce()).listObjects(org.mockito.ArgumentMatchers.argThat(
                (com.aliyun.oss.model.ListObjectsRequest r) -> r.getMarker() != null && !r.getMarker().isBlank()));
    }

    @Test
    void truncatedListingWithoutAnAdvancingMarkerFailsInsteadOfLoopingOrReturningPartialHistory() {
        OssImageProperties properties = new OssImageProperties();
        properties.setEndpoint("https://oss.example.invalid");
        properties.setAccessKeyId("test-id");
        properties.setAccessKeySecret("test-secret");
        properties.setBucketName("test-bucket");
        OSS oss = mock(OSS.class);
        var page = new com.aliyun.oss.model.ObjectListing();
        page.setTruncated(true);
        when(oss.listObjects(any(com.aliyun.oss.model.ListObjectsRequest.class))).thenReturn(page);
        var store = new OssImageAssetStore(properties, oss);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> store.recent("u", 500))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("pagination marker");
        verify(oss, times(1)).listObjects(any(com.aliyun.oss.model.ListObjectsRequest.class));
    }

    @Test
    void deletesOnlyTheExpiredUploadedVersionAndKeepsItsGeneratedRevision() throws Exception {
        OssImageProperties properties = new OssImageProperties();
        properties.setEndpoint("https://oss.example.invalid");
        properties.setAccessKeyId("test-id");
        properties.setAccessKeySecret("test-secret");
        properties.setBucketName("test-bucket");
        Map<String, byte[]> objects = new ConcurrentHashMap<>();
        OSS oss = mockInMemoryOss(objects);
        OssImageAssetStore store = new OssImageAssetStore(properties, oss);

        var uploaded = store.saveIncoming("wechat-user", "temporary source", new byte[]{1, 2, 3}, "image/png");
        assertThat(store.markTemporaryVersion("wechat-user", uploaded, Instant.now().minusSeconds(5))).isTrue();
        var generated = store.saveRevision(
                "wechat-user", uploaded.assetId(), "generated revision", new byte[]{4, 5, 6}, null);

        assertThat(store.deleteTemporaryVersion(
                "wechat-user", uploaded.assetId(), uploaded.version(), Instant.now())).isTrue();

        assertThat(store.find("wechat-user", uploaded.assetId(), uploaded.version())).isEmpty();
        assertThat(store.find("wechat-user", generated.assetId(), generated.version())).contains(generated);
        assertThat(store.latest("wechat-user", uploaded.assetId())).contains(generated);
        assertThat(objects.keySet()).anyMatch(key -> key.endsWith("/v2.png"));
        assertThat(objects.keySet()).noneMatch(key -> key.endsWith("/v1.png"));
    }

    private static OSS mockInMemoryOss(Map<String, byte[]> objects) throws Exception {
        OSS oss = mock(OSS.class);
        org.mockito.Mockito.when(oss.putObject(
                        eq("test-bucket"), org.mockito.ArgumentMatchers.anyString(),
                        any(InputStream.class), any(ObjectMetadata.class)))
                .thenAnswer(invocation -> {
                    String key = invocation.getArgument(1);
                    try (InputStream input = invocation.getArgument(2)) {
                        objects.put(key, input.readAllBytes());
                    }
                    return null;
                });
        org.mockito.Mockito.when(oss.doesObjectExist(eq("test-bucket"), org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(invocation -> objects.containsKey(invocation.getArgument(1)));
        org.mockito.Mockito.when(oss.getObject(eq("test-bucket"), org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(invocation -> {
                    byte[] bytes = objects.get(invocation.getArgument(1));
                    if (bytes == null) throw new IllegalStateException("OSS object not found");
                    com.aliyun.oss.model.OSSObject object = new com.aliyun.oss.model.OSSObject();
                    object.setObjectContent(new ByteArrayInputStream(bytes));
                    return object;
                });
        org.mockito.Mockito.when(oss.listObjects(any(com.aliyun.oss.model.ListObjectsRequest.class)))
                .thenAnswer(invocation -> {
                    com.aliyun.oss.model.ListObjectsRequest request = invocation.getArgument(0);
                    String prefix = request.getPrefix();
                    com.aliyun.oss.model.ObjectListing listing = new com.aliyun.oss.model.ObjectListing();
                    // Intentionally small pages reproduce the real OSS first-page omission.
                    var remaining = objects.keySet().stream().filter(key -> key.startsWith(prefix))
                            .filter(key -> request.getMarker() == null || key.compareTo(request.getMarker()) > 0)
                            .sorted().toList();
                    var page = remaining.stream().limit(2).toList();
                    listing.setTruncated(remaining.size() > page.size());
                    if (listing.isTruncated()) listing.setNextMarker(page.getLast());
                    page.forEach(key -> {
                        com.aliyun.oss.model.OSSObjectSummary summary =
                                new com.aliyun.oss.model.OSSObjectSummary();
                        summary.setBucketName("test-bucket");
                        summary.setKey(key);
                        listing.addObjectSummary(summary);
                    });
                    return listing;
                });
        org.mockito.Mockito.doAnswer(invocation -> {
            objects.remove(invocation.getArgument(1));
            return null;
        }).when(oss).deleteObject(eq("test-bucket"), org.mockito.ArgumentMatchers.anyString());
        return oss;
    }
}
