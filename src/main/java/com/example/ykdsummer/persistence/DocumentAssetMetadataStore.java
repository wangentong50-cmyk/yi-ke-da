package com.example.ykdsummer.persistence;

import com.example.ykdsummer.bot.file.LocalDocumentAssetStore.StoredDocument;

/** Durable document asset index. Object bytes stay in OSS or the local development store. */
public interface DocumentAssetMetadataStore {
    void record(String userId, StoredDocument document, String storageProvider);

    /** Removes the operational index after its exact object version has been deleted. */
    default boolean deleteVersion(String userId, String assetId, int version) { return true; }

    static DocumentAssetMetadataStore disabled() { return Disabled.INSTANCE; }

    enum Disabled implements DocumentAssetMetadataStore {
        INSTANCE;
        @Override public void record(String userId, StoredDocument document, String storageProvider) { }
    }
}
