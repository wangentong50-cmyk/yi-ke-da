package com.example.ykdsummer.fashion.application;

import io.qdrant.client.QdrantClient;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Creates isolated Qdrant stores for explicit maintenance workflows. */
@Component
@ConditionalOnProperty(
        name = {"app.persistence.enabled", "app.fashion.semantic.enabled"},
        havingValue = "true")
public class FashionShadowVectorStoreFactory {
    private static final Duration QDRANT_TIMEOUT = Duration.ofSeconds(10);

    private final QdrantClient client;
    private final EmbeddingModel embeddingModel;

    public FashionShadowVectorStoreFactory(QdrantClient client,
            @Qualifier("fashionEmbeddingModel") EmbeddingModel embeddingModel) {
        this.client = client;
        this.embeddingModel = embeddingModel;
    }

    public boolean exists(String collectionName) {
        try {
            return client.collectionExistsAsync(collectionName, QDRANT_TIMEOUT)
                    .get(QDRANT_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        } catch (Exception failure) {
            throw new IllegalStateException("Could not inspect shadow collection " + collectionName, failure);
        }
    }

    public VectorStore createNew(String collectionName) {
        if (exists(collectionName)) {
            throw new IllegalStateException("Shadow collection already exists: " + collectionName);
        }
        QdrantVectorStore store = QdrantVectorStore.builder(client, embeddingModel)
                .collectionName(collectionName)
                .initializeSchema(true)
                .build();
        try {
            store.afterPropertiesSet();
            return store;
        } catch (Exception failure) {
            throw new IllegalStateException("Could not initialize shadow collection " + collectionName, failure);
        }
    }

    public long count(String collectionName) {
        try {
            return client.countAsync(collectionName, QDRANT_TIMEOUT)
                    .get(QDRANT_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
        } catch (Exception failure) {
            throw new IllegalStateException("Could not count shadow collection " + collectionName, failure);
        }
    }
}
