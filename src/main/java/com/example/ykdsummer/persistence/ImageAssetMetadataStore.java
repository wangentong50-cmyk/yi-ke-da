package com.example.ykdsummer.persistence;

import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import java.time.Instant;
import java.util.List;

public interface ImageAssetMetadataStore {
    void record(String userId, StoredImage image, String storageProvider);

    default void markTemporary(String userId, StoredImage image, Instant expiresAt) { }

    default List<TemporaryImage> expiredTemporary(Instant now, int limit) { return List.of(); }

    /** Returns still-live uploaded images for recovering a temporary multi-image batch. */
    default List<TemporaryImage> recentTemporary(String userId, Instant now, int limit) { return List.of(); }

    /**
     * Deletes the operational asset-version row only when no durable wardrobe/try-on record
     * references it. Foreign-key restrictions are the final safety boundary.
     */
    default boolean deleteUnreferencedVersion(String userId, String assetId, int version) { return true; }

    /** An active visual operation retains this source version beyond its upload TTL. */
    default boolean hasActiveWork(String userId, String assetId, int version) { return false; }

    default void forgetTemporary(String userId, String assetId, int version) { }

    static ImageAssetMetadataStore disabled() { return Disabled.INSTANCE; }

    record TemporaryImage(String userId, String assetId, int version, Instant expiresAt) { }

    enum Disabled implements ImageAssetMetadataStore {
        INSTANCE;
        @Override public void record(String userId, StoredImage image, String storageProvider) { }
    }
}
