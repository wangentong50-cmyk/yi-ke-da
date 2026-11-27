package com.example.ykdsummer.ai.memory;

import io.qdrant.client.QdrantClient;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(name = {"app.persistence.enabled", "app.ai.memory.enabled", "app.ai.memory.semantic-enabled", "app.fashion.semantic.enabled"}, havingValue = "true")
public class ConversationVectorConfiguration {
    @Bean("conversationHistoryVectorStore")
    VectorStore conversationHistoryVectorStore(@Qualifier("fashionQdrantClient") QdrantClient client,
            @Qualifier("fashionEmbeddingModel") EmbeddingModel embeddings,
            @Value("${app.ai.memory.vector-collection:ykd_chat_history_v1}") String collection,
            @Value("${app.fashion.semantic.collection-name:ykd_fashion_wardrobe_v1}") String wardrobeCollection) {
        if (collection.isBlank() || collection.equals(wardrobeCollection)) {
            throw new IllegalArgumentException("Conversation vectors require a separate collection");
        }
        return QdrantVectorStore.builder(client, embeddings).collectionName(collection).initializeSchema(true).build();
    }
}
