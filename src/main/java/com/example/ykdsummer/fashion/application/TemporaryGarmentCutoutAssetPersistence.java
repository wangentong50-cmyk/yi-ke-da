package com.example.ykdsummer.fashion.application;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Short-lived MySQL pointer to cutout bytes kept in the configured image asset store. */
public interface TemporaryGarmentCutoutAssetPersistence {
    Optional<Asset> find(String userId, String referenceId, String sourceAssetId,
                         int sourceVersion, String sourceHash, Instant now);

    void save(String userId, Asset asset);

    List<Asset> expired(Instant now, int limit);

    void delete(Asset asset);

    record Asset(long id, String referenceId, String sourceAssetId, int sourceVersion,
                 String sourceHash, String ownerId, String resultAssetId, int resultVersion,
                 Instant expiresAt, String appearancePolicy) {
        public Asset(long id, String referenceId, String sourceAssetId, int sourceVersion, String sourceHash,
                     String ownerId, String resultAssetId, int resultVersion, Instant expiresAt) {
            this(id, referenceId, sourceAssetId, sourceVersion, sourceHash, ownerId, resultAssetId, resultVersion, expiresAt, "");
        }
    }
}
