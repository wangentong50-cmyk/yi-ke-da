package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore.TemporaryImage;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class TemporaryImageBufferCleanupServiceTest {

    @Test
    void deletesExpiredTemporaryUploadWhenNoDurableReferenceExists() throws Exception {
        LocalImageAssetStore images = new LocalImageAssetStore(Files.createTempDirectory("temp-buffer-cleanup"));
        var uploaded = images.saveIncoming("user-a", "person", new byte[]{1, 2, 3}, "image/png");
        Instant expiry = Instant.now().minusSeconds(5);
        images.markTemporaryVersion("user-a", uploaded, expiry);
        ImageAssetMetadataStore metadata = mock(ImageAssetMetadataStore.class);
        TemporaryImage temporary = new TemporaryImage("user-a", uploaded.assetId(), uploaded.version(), expiry);
        when(metadata.expiredTemporary(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of(temporary));
        when(metadata.deleteUnreferencedVersion("user-a", uploaded.assetId(), uploaded.version())).thenReturn(true);
        MultiImageEditPlanner planner = new MultiImageEditPlanner(null, new ObjectMapper());
        planner.rememberBatch("user-a", List.of(uploaded));
        TemporaryImageBufferCleanupService cleanup =
                new TemporaryImageBufferCleanupService(images, new ImageTaskStatusStore(), planner);
        cleanup.setMetadataStore(metadata);

        cleanup.cleanupExpired();

        assertThat(images.find("user-a", uploaded.assetId(), uploaded.version())).isEmpty();
        assertThat(planner.recentBatch("user-a")).isEmpty();
        verify(metadata).forgetTemporary("user-a", uploaded.assetId(), uploaded.version());
    }

    @Test
    void preservesUploadReferencedByDurableWardrobeData() throws Exception {
        LocalImageAssetStore images = new LocalImageAssetStore(Files.createTempDirectory("temp-buffer-protected"));
        var uploaded = images.saveIncoming("user-a", "wardrobe source", new byte[]{1, 2, 3}, "image/png");
        Instant expiry = Instant.now().minusSeconds(5);
        images.markTemporaryVersion("user-a", uploaded, expiry);
        ImageAssetMetadataStore metadata = mock(ImageAssetMetadataStore.class);
        when(metadata.expiredTemporary(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of(new TemporaryImage("user-a", uploaded.assetId(), uploaded.version(), expiry)));
        when(metadata.deleteUnreferencedVersion("user-a", uploaded.assetId(), uploaded.version())).thenReturn(false);
        TemporaryImageBufferCleanupService cleanup = new TemporaryImageBufferCleanupService(images,
                new ImageTaskStatusStore(), new MultiImageEditPlanner(null, new ObjectMapper()));
        cleanup.setMetadataStore(metadata);

        cleanup.cleanupExpired();

        assertThat(images.find("user-a", uploaded.assetId(), uploaded.version())).contains(uploaded);
        verify(metadata).forgetTemporary("user-a", uploaded.assetId(), uploaded.version());
    }

    @Test
    void defersCleanupWhileAnEditTaskUsesTheSourceImage() throws Exception {
        LocalImageAssetStore images = new LocalImageAssetStore(Files.createTempDirectory("temp-buffer-active"));
        var uploaded = images.saveIncoming("user-a", "person", new byte[]{1, 2, 3}, "image/png");
        Instant expiry = Instant.now().minusSeconds(5);
        images.markTemporaryVersion("user-a", uploaded, expiry);
        ImageAssetMetadataStore metadata = mock(ImageAssetMetadataStore.class);
        when(metadata.expiredTemporary(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of(new TemporaryImage("user-a", uploaded.assetId(), uploaded.version(), expiry)));
        ImageTaskStatusStore tasks = new ImageTaskStatusStore();
        tasks.start("user-a", ImageTaskStatusStore.Operation.MULTI_REVISION, "edit",
                uploaded.assetId() + "|img_garment0001", 1);
        TemporaryImageBufferCleanupService cleanup = new TemporaryImageBufferCleanupService(images, tasks,
                new MultiImageEditPlanner(null, new ObjectMapper()));
        cleanup.setMetadataStore(metadata);

        cleanup.cleanupExpired();

        assertThat(images.find("user-a", uploaded.assetId(), uploaded.version())).contains(uploaded);
        verify(metadata).expiredTemporary(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt());
        verify(metadata, never()).deleteUnreferencedVersion("user-a", uploaded.assetId(), uploaded.version());
    }

    @Test
    void defersCleanupForPersistedRevisionEvenWhenTheTaskIsNotInMemory() throws Exception {
        LocalImageAssetStore images = new LocalImageAssetStore(Files.createTempDirectory("temp-buffer-persisted-edit"));
        var uploaded = images.saveIncoming("user-a", "person", new byte[]{1, 2, 3}, "image/png");
        Instant expiry = Instant.now().minusSeconds(5);
        images.markTemporaryVersion("user-a", uploaded, expiry);
        ImageAssetMetadataStore metadata = mock(ImageAssetMetadataStore.class);
        when(metadata.expiredTemporary(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of(new TemporaryImage("user-a", uploaded.assetId(), uploaded.version(), expiry)));
        when(metadata.hasActiveWork("user-a", uploaded.assetId(), uploaded.version())).thenReturn(true);
        TemporaryImageBufferCleanupService cleanup = new TemporaryImageBufferCleanupService(images,
                new ImageTaskStatusStore(), new MultiImageEditPlanner(null, new ObjectMapper()));
        cleanup.setMetadataStore(metadata);

        cleanup.cleanupExpired();

        assertThat(images.find("user-a", uploaded.assetId(), uploaded.version())).contains(uploaded);
        verify(metadata, never()).deleteUnreferencedVersion("user-a", uploaded.assetId(), uploaded.version());
        verify(metadata, never()).forgetTemporary("user-a", uploaded.assetId(), uploaded.version());
    }
}
