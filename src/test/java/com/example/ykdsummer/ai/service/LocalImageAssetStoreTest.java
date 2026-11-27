package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class LocalImageAssetStoreTest {

    @Test
    void editReferenceReadsPinnedOwnedBytesWithoutRequestingASignedUrl() throws Exception {
        LocalImageAssetStore store = new LocalImageAssetStore(Files.createTempDirectory("owned-edit-reference")) {
            @Override public String signedReadUrl(StoredImage image) {
                throw new AssertionError("Editing must not download a signed URL");
            }
        };
        var original = store.saveIncoming("user-a", "top", new byte[]{1,2,3}, "image/png");
        store.saveRevision("user-a", original.assetId(), "new", new byte[]{4,5,6}, null);
        assertThat(store.imageEditReference(original)).isEqualTo("data:image/png;base64,AQID");
    }

    @Test
    void isolatesNewImagesAndKeepsRevisionHistoryAcrossStoreRestart() throws Exception {
        Path root = Files.createTempDirectory("image-assets");
        LocalImageAssetStore store = new LocalImageAssetStore(root);

        var cat = store.saveGenerated("user-a", "一只橘猫", new byte[]{1, 2}, "https://example/cat");
        var dog = store.saveGenerated("user-a", "一只小狗", new byte[]{3, 4}, "https://example/dog");
        var catV2 = store.saveRevision("user-a", cat.assetId(), "把橘猫改成白猫", new byte[]{5, 6}, null);
        var annotated = store.annotate("user-a", cat.assetId(), "一只白猫坐在木桌上").orElseThrow();

        assertThat(cat.assetId()).isNotEqualTo(dog.assetId());
        assertThat(catV2.assetId()).isEqualTo(cat.assetId());
        assertThat(catV2.version()).isEqualTo(2);
        assertThat(annotated.tags()).contains("白猫", "木桌");
        assertThat(store.current("user-a")).contains(annotated);
        assertThat(store.recent("user-a", 8)).extracting(LocalImageAssetStore.StoredImage::assetId)
                .contains(cat.assetId(), dog.assetId());

        LocalImageAssetStore restarted = new LocalImageAssetStore(root);
        assertThat(restarted.current("user-a")).isPresent();
        assertThat(restarted.current("user-a").orElseThrow().assetId()).isEqualTo(cat.assetId());
        assertThat(restarted.find("user-a", cat.assetId(), 1)).isPresent();
        assertThat(restarted.latest("user-a", cat.assetId()).orElseThrow().tags()).contains("白猫");
    }

    @Test
    void clearsOnlyTheCurrentPointerAndKeepsImageVersions() throws Exception {
        Path root = Files.createTempDirectory("image-assets");
        LocalImageAssetStore store = new LocalImageAssetStore(root);
        var saved = store.saveGenerated("user-a", "一只猫", new byte[]{1, 2, 3}, null);

        assertThat(store.clearCurrent("user-a")).isTrue();
        assertThat(store.current("user-a")).isEmpty();
        assertThat(store.find("user-a", saved.assetId(), saved.version())).contains(saved);
        assertThat(new LocalImageAssetStore(root).current("user-a")).isEmpty();
    }

    @Test
    void isolatesUsersWhoseJavaHashCodesCollide() throws Exception {
        assertThat("Aa".hashCode()).isEqualTo("BB".hashCode());
        Path root = Files.createTempDirectory("image-assets-collision");
        LocalImageAssetStore store = new LocalImageAssetStore(root);

        var firstUsersImage = store.saveGenerated("Aa", "private", new byte[]{1, 2, 3}, null);

        assertThat(store.current("BB")).isEmpty();
        assertThat(store.find("BB", firstUsersImage.assetId(), firstUsersImage.version())).isEmpty();
        assertThat(store.recent("BB", 10)).isEmpty();
    }

    @Test
    void annotatesTheInspectedVersionWithoutChangingTheLatestRevision() throws Exception {
        LocalImageAssetStore store = new LocalImageAssetStore(Files.createTempDirectory("image-asset-versions"));
        var original = store.saveIncoming("user-a", "uploaded top", new byte[]{1, 2, 3}, "image/png");
        var revised = store.saveRevision("user-a", original.assetId(), "edited result", new byte[]{4, 5, 6}, null);

        var annotatedOriginal = store.annotate(
                "user-a", original.assetId(), original.version(), "白色衬衫").orElseThrow();

        assertThat(annotatedOriginal.version()).isEqualTo(original.version());
        assertThat(annotatedOriginal.tags()).contains("白色衬衫");
        assertThat(store.find("user-a", original.assetId(), revised.version()).orElseThrow().tags()).isEmpty();
        assertThat(store.latest("user-a", original.assetId()).orElseThrow().version()).isEqualTo(revised.version());
    }

    @Test
    void reusesDurableIncomingImageIdentityAcrossStoreRestart() throws Exception {
        Path root = Files.createTempDirectory("durable-incoming-image");
        byte[] bytes = new byte[]{10, 20, 30, 40};
        LocalImageAssetStore firstProcess = new LocalImageAssetStore(root);
        var first = firstProcess.saveIncomingIdempotent(
                "user-a", "识别这件衣服", bytes, "image/png", "message-42:image:0");

        LocalImageAssetStore restarted = new LocalImageAssetStore(root);
        var retried = restarted.saveIncomingIdempotent(
                "user-a", "识别这件衣服", bytes, "image/png", "message-42:image:0");

        assertThat(retried.assetId()).isEqualTo(first.assetId());
        assertThat(retried.version()).isEqualTo(1);
        assertThat(restarted.readBytes(retried)).containsExactly(bytes);
        assertThat(restarted.recent("user-a", 10)).hasSize(1);
    }

    @Test
    void deletesOnlyExpiredTemporaryUploadVersionAndKeepsGeneratedRevision() throws Exception {
        Path root = Files.createTempDirectory("temporary-image-assets");
        LocalImageAssetStore store = new LocalImageAssetStore(root);
        var uploaded = store.saveIncoming("user-a", "temporary person image", new byte[]{1, 2, 3}, "image/png");
        var revision = store.saveRevision("user-a", uploaded.assetId(), "try-on output", new byte[]{4, 5, 6}, null);
        Instant expiresAt = Instant.parse("2026-09-23T10:00:00Z");
        assertThat(store.markTemporaryVersion("user-a", uploaded, expiresAt)).isTrue();

        assertThat(store.deleteTemporaryVersion("user-a", uploaded.assetId(), 1,
                expiresAt.minusSeconds(1))).isFalse();
        assertThat(store.deleteTemporaryVersion("user-a", uploaded.assetId(), 1,
                expiresAt.plusSeconds(1))).isTrue();

        assertThat(store.find("user-a", uploaded.assetId(), 1)).isEmpty();
        assertThat(store.find("user-a", uploaded.assetId(), revision.version())).contains(revision);
        assertThat(Files.exists(revision.file())).isTrue();
        assertThat(store.current("user-a")).contains(revision);
    }

    @Test
    void cannotMarkOrDeleteGeneratedImagesAsTemporaryUploads() throws Exception {
        LocalImageAssetStore store = new LocalImageAssetStore(Files.createTempDirectory("generated-image-assets"));
        var generated = store.saveGenerated("user-a", "generated illustration", new byte[]{7, 8, 9}, null);
        Instant expired = Instant.parse("2026-09-23T10:00:00Z");

        assertThat(store.markTemporaryVersion("user-a", generated, expired)).isFalse();
        assertThat(store.deleteTemporaryVersion("user-a", generated.assetId(), generated.version(),
                expired.plusSeconds(1))).isFalse();
        assertThat(store.find("user-a", generated.assetId(), generated.version())).contains(generated);
    }
}
